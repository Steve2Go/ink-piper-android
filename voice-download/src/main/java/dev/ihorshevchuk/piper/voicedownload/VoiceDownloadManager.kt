package dev.ihorshevchuk.piper.voicedownload

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.ihorshevchuk.piper.tts.FileVoiceStore
import dev.ihorshevchuk.piper.tts.VoiceLabels
import dev.ihorshevchuk.piper.tts.VoicePrefs
import java.io.File
import java.io.InterruptedIOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Downloads Piper voices into the directory the TTS service scans
 * ([FileVoiceStore]), and deletes them again.
 *
 * Threading: one background serial executor for all downloads, shared by
 * every instance; [Listener] callbacks are posted to the main thread.
 *
 * Download state is session-scoped: every attempt gets a
 * token from [DownloadSessions], and progress / completion / error
 * delivery plus cleanup are token-gated, so a cancelled download and
 * its immediate replacement cannot corrupt each other. A cancelled
 * session ends silently - cancelling is not an error (the row
 * returns to the download state).
 *
 * Coexistence with [dev.ihorshevchuk.piper.tts.PiperTtsService] (same
 * process, same filesDir):
 * - Files download to `<name>.onnx.part` and are atomically renamed only
 *   after size/MD5 verification, so the service's voice scan never sees a
 *   partial model.
 * - Re-downloading a voice the service currently has loaded is safe: the
 *   native engine reads the file at load time, so the running engine keeps
 *   the old data until the service next loads that voice.
 * - Deleting the active voice clears the active-voice preference; the
 *   service falls back to another installed voice on its next request.
 *   A voice that is downloading cannot be deleted until it finishes or is
 *   cancelled.
 */
class VoiceDownloadManager(
    context: Context,
    private val voicesDir: File = File(context.filesDir, FileVoiceStore.VOICES_DIR_NAME)
        .apply { mkdirs() },
    private val prefs: VoicePrefs = VoicePrefs(context.applicationContext),
    private val catalog: VoiceCatalog = VoiceCatalog(
        cacheFile = File(context.cacheDir, CATALOG_CACHE_FILE)
    ),
    private val downloader: FileDownloader = HttpFileDownloader(),
    private val formatStore: VoiceFormatStore = VoiceFormatStore(context.applicationContext),
    private val streamingStore: StreamingVoicesStore =
        StreamingVoicesStore(context.applicationContext)
) {

    interface Listener {
        fun onProgress(entry: VoiceCatalogEntry, bytesDownloaded: Long, totalBytes: Long)
        fun onComplete(entry: VoiceCatalogEntry)
        fun onError(entry: VoiceCatalogEntry, message: String)
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    // Downloads belong to the app, not to the screen that started
    // them: every manager shares one executor and one session registry
    // (see the companion object). A screen that is reopened - or opened
    // again by a link - while a voice is downloading sees that download
    // and can [attach] to it instead of starting a second one onto the
    // same partial file.
    private val executor get() = sharedExecutor

    /** Session registry: the per-key state, token-gated (see class doc). */
    internal val sessions get() = sharedSessions
    private val futures get() = sharedFutures

    /** Catalog entries; serves the disk cache offline. */
    @Throws(java.io.IOException::class)
    fun fetchCatalog(forceRefresh: Boolean = false): List<VoiceCatalogEntry> =
        catalog.getCatalog(forceRefresh).also(::syncLabels)

    /**
     * Brings the sidecars of installed catalog voices in line with the
     * catalog (see [VoiceLabels]), so a voice the catalog relabels - or
     * one installed before it had labels - is registered with the
     * system as the catalog now says. Voices the catalog does not list
     * (imported models) are left alone. Returns how many changed.
     */
    fun syncLabels(entries: List<VoiceCatalogEntry>): Int {
        var changed = 0
        for (entry in entries) {
            try {
                if (isInstalled(entry) &&
                    VoiceLabels.write(voicesDir, entry.key, entry.systemLabels())
                ) {
                    changed++
                }
            } catch (e: Exception) {
                Log.w(TAG, "label sync failed: ${entry.key}", e)
            }
        }
        if (changed > 0) Log.i(TAG, "updated labels of $changed installed voice(s)")
        return changed
    }

    /** Keys of fully downloaded voices (`<key>.onnx` present). */
    fun installedKeys(): Set<String> =
        try {
            FileVoiceStore(voicesDir).listVoices().map { it.name }.toSet()
        } catch (e: Exception) {
            Log.w(TAG, "installedKeys failed", e)
            emptySet()
        }

    /**
     * True when the voice is fully present: either its model file, or
     * a complete encoder/decoder pair (a split download stores no
     * model file). A partial pair is not an installation.
     */
    fun isInstalled(entry: VoiceCatalogEntry): Boolean =
        File(voicesDir, entry.modelFileName).isFile ||
            FileVoiceStore.hasCompleteSplitPair(voicesDir, entry.key)

    fun isDownloading(key: String): Boolean = sessions.isDownloading(key)

    /**
     * Starts downloading [entry]'s model + config in the format chosen
     * in Settings ([VoiceFormatStore.current], read once at start;
     * installed voices keep their format). The model is always stored
     * under the fixed name `<key>.onnx`, whichever build was fetched -
     * except a streaming download (Streaming voices on, Standard
     * format, split offered), which stores the encoder/decoder pair
     * under `<key>.encoder.onnx` / `<key>.decoder.onnx` INSTEAD of the
     * model file: the engine loads the pair from those names, so the
     * full model would be dead weight. Returns false (and calls
     * nothing) when the voice is already installed or already
     * downloading.
     */
    fun download(entry: VoiceCatalogEntry, listener: Listener?): Boolean {
        if (isInstalled(entry)) {
            Log.i(TAG, "already installed: ${entry.key}")
            return false
        }
        if (isDownloading(entry.key)) {
            Log.i(TAG, "already downloading: ${entry.key}")
            return false
        }
        val token = sessions.begin(entry.key)
        // Callbacks go through a relay, so a later screen can take
        // them over (see [attach]).
        val relay = Relay(listener)
        relays[token] = relay
        val format = formatStore.current
        val streaming = streamingStore.enabled
        val future = executor.submit {
            try {
                runDownload(entry, token, format, streaming, relay)
                if (sessions.isCurrent(entry.key, token) &&
                    !sessions.isCancelled(token)
                ) {
                    postComplete(entry, relay)
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                onDownloadFailed(entry, token, relay, "cancelled")
            } catch (e: InterruptedIOException) {
                onDownloadFailed(entry, token, relay, "cancelled")
            } catch (e: Exception) {
                Log.w(TAG, "download failed: ${entry.key}", e)
                onDownloadFailed(entry, token, relay, e.message ?: "download failed")
                // The .part file is intentionally left behind for resume.
            } finally {
                // Token-gated teardown: a stale session cannot remove a
                // replacement session's registration.
                sessions.end(entry.key, token)
                futures.remove(token)
                relays.remove(token)
            }
        }
        futures[token] = future
        return true
    }

    /**
     * Sends the callbacks of [key]'s running download to [listener]
     * from now on, in place of whoever started it. Returns false when
     * [key] is not downloading. Call on the main thread.
     */
    fun attach(key: String, listener: Listener?): Boolean {
        val token = sessions.current(key) ?: return false
        val relay = relays[token] ?: return false
        relay.target = listener
        return true
    }

    /** Forwards to whichever listener currently follows the download. */
    private class Relay(@Volatile var target: Listener?) : Listener {
        override fun onProgress(entry: VoiceCatalogEntry, bytesDownloaded: Long, totalBytes: Long) {
            target?.onProgress(entry, bytesDownloaded, totalBytes)
        }

        override fun onComplete(entry: VoiceCatalogEntry) {
            target?.onComplete(entry)
        }

        override fun onError(entry: VoiceCatalogEntry, message: String) {
            target?.onError(entry, message)
        }
    }

    /**
     * Reports a failed download - unless this session was cancelled or
     * superseded, in which case it ends silently (its replacement owns
     * the row state now).
     */
    private fun onDownloadFailed(
        entry: VoiceCatalogEntry,
        token: UUID,
        listener: Listener?,
        message: String
    ) {
        if (!sessions.isCurrent(entry.key, token)) return
        if (sessions.isCancelled(token)) return
        postError(entry, listener, message)
    }

    /** Cancels the current session for [key]; the partial file is kept for resume. */
    fun cancel(key: String) {
        val token = sessions.cancel(key) ?: return
        futures[token]?.cancel(true)
    }

    /**
     * Deletes an installed voice. Returns false when the voice is
     * downloading (cancel first) or not installed. When the deleted voice
     * was the active one, the active-voice preference is cleared so the TTS
     * service falls back to another installed voice.
     */
    fun delete(key: String): Boolean {
        if (isDownloading(key)) return false
        // Every file form a voice can take: model + config, the split
        // pair, and pair parts parked by the streaming setting - an
        // uninstall removes them all, whatever state the toggle is in.
        val files = listOf(
            File(voicesDir, "$key.onnx"),
            File(voicesDir, "$key.onnx.json"),
            File(voicesDir, FileVoiceStore.encoderFileName(key)),
            File(voicesDir, FileVoiceStore.decoderFileName(key)),
            File(voicesDir, FileVoiceStore.encoderFileName(key) +
                StreamingPairSwitch.DISABLED_SUFFIX),
            File(voicesDir, FileVoiceStore.decoderFileName(key) +
                StreamingPairSwitch.DISABLED_SUFFIX)
        )
        if (files.none { it.isFile }) return false
        files.forEach { it.delete() }
        // The catalog sidecar goes with the voice.
        File(voicesDir, VoiceLabels.fileName(key)).delete()
        if (prefs.activeModelName == key) {
            prefs.clear()
            Log.i(TAG, "cleared active voice after deleting $key")
        }
        Log.i(TAG, "deleted voice $key")
        return true
    }

    private fun runDownload(
        entry: VoiceCatalogEntry,
        token: UUID,
        format: VoiceFormat,
        streaming: Boolean,
        listener: Listener?
    ) {
        // A cancel that landed between the config and model files (or
        // before the task even started) stops the session here: the
        // cancelled set is checked before each file.
        if (sessions.isCancelled(token)) throw InterruptedIOException("cancelled")

        val split = if (streaming) entry.streamingSplit(format) else null
        val total = entry.effectiveTotalSizeBytes(format, streaming)
        var base = 0L
        val modelDest = File(voicesDir, entry.modelFileName)
        val configDest = File(voicesDir, entry.configFileName)

        postProgress(entry, token, listener, 0, total)
        // The sidecar first: the TTS service lists a voice as soon as
        // its model file lands, and must already know its languages.
        VoiceLabels.write(voicesDir, entry.key, entry.systemLabels())
        if (split != null) {
            // Streaming storage: the encoder/decoder pair replaces the
            // model file. Each part is verified against the catalog's
            // size + MD5 like any other download.
            downloader.download(
                url = split.encoder.modelUrl,
                dest = File(voicesDir, entry.encoderFileName),
                expectedSize = split.encoder.sizeBytes,
                expectedMd5 = split.encoder.md5Digest,
                onProgress = { d, _ ->
                    postProgress(entry, token, listener, d, total)
                }
            )
            base = split.encoder.sizeBytes
            if (sessions.isCancelled(token)) throw InterruptedIOException("cancelled")
            downloader.download(
                url = split.decoder.modelUrl,
                dest = File(voicesDir, entry.decoderFileName),
                expectedSize = split.decoder.sizeBytes,
                expectedMd5 = split.decoder.md5Digest,
                onProgress = { d, _ -> postProgress(entry, token, listener, base + d, total) }
            )
            base = split.totalSizeBytes
        } else {
            downloader.download(
                url = entry.effectiveOnnxUrl(format),
                dest = modelDest,
                // Variants carry no MD5: size-only verification for INT8.
                expectedSize = entry.effectiveOnnxSizeBytes(format),
                expectedMd5 = entry.effectiveOnnxMd5(format),
                onProgress = { d, _ ->
                    postProgress(entry, token, listener, d, total)
                    base = d
                }
            )
            base = entry.effectiveOnnxSizeBytes(format)
        }
        if (entry.configUrl != null) {
            if (sessions.isCancelled(token)) throw InterruptedIOException("cancelled")
            downloader.download(
                url = entry.configUrl,
                dest = configDest,
                expectedSize = entry.configSizeBytes,
                expectedMd5 = entry.configMd5,
                onProgress = { d, _ -> postProgress(entry, token, listener, base + d, total) }
            )
        }
        // Final flush so the UI lands on 100%.
        postProgress(entry, token, listener, total, total)
        Log.i(TAG, "downloaded ${entry.key}")
    }

    /** Progress is delivered only while [token] is the live, uncancelled session. */
    private fun postProgress(
        entry: VoiceCatalogEntry,
        token: UUID,
        listener: Listener?,
        downloaded: Long,
        total: Long
    ) {
        if (listener == null) return
        if (!sessions.isCurrent(entry.key, token) || sessions.isCancelled(token)) return
        mainHandler.post { listener.onProgress(entry, downloaded, total) }
    }

    private fun postComplete(entry: VoiceCatalogEntry, listener: Listener?) {
        if (listener == null) return
        mainHandler.post { listener.onComplete(entry) }
    }

    private fun postError(entry: VoiceCatalogEntry, listener: Listener?, message: String) {
        if (listener == null) return
        mainHandler.post { listener.onError(entry, message) }
    }

    companion object {
        private const val TAG = "VoiceDownloadManager"
        private const val CATALOG_CACHE_FILE = "voices_catalog.json"

        // Process-wide download state (see the note at the top of the class).
        private val sharedExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "voice-download").apply { isDaemon = true }
        }
        private val sharedSessions = DownloadSessions()
        private val sharedFutures = ConcurrentHashMap<UUID, Future<*>>()
        private val relays = ConcurrentHashMap<UUID, Relay>()
    }
}
