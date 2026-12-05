package dev.ihorshevchuk.piper.voicedownload

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dev.ihorshevchuk.piper.engine.PiperCreateOptions
import dev.ihorshevchuk.piper.engine.PiperEngine
import dev.ihorshevchuk.piper.player.PiperPlayer
import dev.ihorshevchuk.piper.tts.EspeakDataInstaller
import dev.ihorshevchuk.piper.tts.FileVoiceStore
import dev.ihorshevchuk.piper.tts.VoiceListContract
import dev.ihorshevchuk.piper.tts.VoicePrefs
import java.io.File

/**
 * Voice list screen, in two modes:
 *
 * - Language mode (launched with [EXTRA_LANGUAGE_CODE] from the unified
 *   main screen): the voices of ONE group - a canonical language, or a
 *   named group such as "English, various" (see [VoiceGroups]) - the
 *   "not fully tested" warning ABOVE the voices and the "large files"
 *   warning BELOW, "No voices
 *   available" when the language has none. The same screen serves the
 *   "Installed languages" rows and the "All Languages" rows.
 * - Browse mode (no extra; launched from the TTS engine settings via
 *   [VoiceListContract.ACTION_MANAGE_VOICES], as before): installed /
 *   available / all filter + search over the whole catalog.
 *
 * Rows: download with a circular progress
 * ring that IS the cancel control (tap it to cancel), delete,
 * set-active, preview (installed voices synthesize the sample locally),
 * and Play sample on not-installed rows, which streams the hosted
 * sample.mp3 (community sample as fallback) so a voice can
 * be heard before installing. A not-installed row's tap does nothing,
 * while an installed row's tap opens the voice detail in `:app` through
 * [VoiceListContract.ACTION_VOICE_DETAIL]), and a license line when
 * the catalog provides one. Row sizes follow the Voice format
 * setting, read when the list binds.
 *
 * Accessibility: the status line is a polite live region; every button
 * names its voice in its content description; download progress exposes
 * "Downloading <voice>, <n> percent" on focus; terminal states (done,
 * failed, deleted, active changed, preview errors) are announced.
 *
 * A pack's row names the voices inside it, the current language's
 * first. An "InkReader" button beside the title returns to that app
 * when it is installed.
 *
 * Links: the main screen opens this list for an `inkvoices://open`
 * link ([VoiceLinks]) with [EXTRA_VOICE_KEY] and, optionally,
 * [EXTRA_CALLBACK] and [EXTRA_LINK_LANGUAGE]. Once the catalog has
 * loaded the list scrolls to that voice and starts its download unless
 * it is installed; the callback link is opened when the voice is
 * installed (straight away if it already was), never after a failed
 * or cancelled download.
 *
 * Plain Views, no Compose - matching the rest of the app.
 */
class VoiceListActivity : Activity() {

    private lateinit var root: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var emptyView: TextView
    private lateinit var warningTopView: TextView
    private lateinit var warningBottomView: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var adapter: VoiceListAdapter

    private lateinit var manager: VoiceDownloadManager
    private lateinit var prefs: VoicePrefs
    private lateinit var voicesDir: File
    private val player = PiperPlayer()

    /** The group shown in language mode (see [VoiceGroups]); null in browse mode. */
    private var languageCode: String? = null
    private lateinit var titleView: TextView

    /** The voice a link asked for, until the catalog has loaded. */
    private var linkVoiceKey: String? = null
    /** The `L` value of that link: picks the pack voice a callback reports. */
    private var linkLanguage: String? = null
    /** The link to open once [PendingCallback.voiceKey] is installed. */
    private var pendingCallback: PendingCallback? = null
    private var catalogLoading = false
    private var allEntries: List<VoiceCatalogEntry> = emptyList()
    private var installedKeys: Set<String> = emptySet()
    private var filterMode: VoiceFilterMode = VoiceFilterMode.ALL
    private var query: String = ""
    private val rowState = mutableMapOf<String, RowOverlay>()

    @Volatile
    private var previewEngine: PiperEngine? = null
    private var previewThread: Thread? = null

    // Streamed sample playback for not-installed voices.
    private var samplePlayer: MediaPlayer? = null
    private var sampleKey: String? = null
    private var sampleState: RowSampleState = RowSampleState.IDLE
    private var sampleFallbackTried: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        languageCode = intent.getStringExtra(EXTRA_LANGUAGE_CODE)
            ?.let { VoiceGroups.normalize(it) }
        // A link is acted on once: not again when the screen is rebuilt.
        if (savedInstanceState == null) {
            linkVoiceKey = intent.getStringExtra(EXTRA_VOICE_KEY)
            linkLanguage = intent.getStringExtra(EXTRA_LINK_LANGUAGE)
            val callback = VoiceLinks.safeCallback(intent.getStringExtra(EXTRA_CALLBACK))
            val key = linkVoiceKey
            if (key != null && callback != null) {
                pendingCallback = PendingCallback(key, callback, linkLanguage)
            }
        }

        voicesDir = File(filesDir, FileVoiceStore.VOICES_DIR_NAME).apply { mkdirs() }
        prefs = VoicePrefs(this)
        manager = VoiceDownloadManager(this)

        buildLayout()
        setContentView(root)
        loadCatalog(forceRefresh = false)
    }

    override fun onResume() {
        super.onResume()
        // Returning from Settings (or a detail screen) can change the
        // Voice format and the installed set: rebind so sizes and row
        // states follow.
        if (::adapter.isInitialized && allEntries.isNotEmpty()) {
            installedKeys = manager.installedKeys()
            applyFilter()
            // The voice list is re-read when the screen comes back to
            // the front (the catalog keeps its copy for a few minutes).
            loadCatalog(forceRefresh = false, quiet = true)
        }
    }

    override fun onDestroy() {
        stopSample()
        stopPreview()
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Layout
    // ------------------------------------------------------------------

    private fun buildLayout() {
        val pad = dp(16)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val title = TextView(this).apply {
            text = languageCode?.let { VoiceGroups.displayName(it) }
                ?: getString(R.string.voice_list_title)
            textSize = 20f
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        titleView = title
        this.title = title.text
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(title)
        }
        // Back to InkReader, the app these voices are installed for.
        if (InkReaderApp.launchIntent(this) != null) {
            header.addView(Button(this).apply {
                text = InkReaderApp.NAME
                contentDescription = InkReaderApp.NAME
                isAllCaps = false
                setOnClickListener { InkReaderApp.open(this@VoiceListActivity) }
            })
        }
        statusView = TextView(this).apply {
            textSize = 14f
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        warningTopView = warningView(R.string.warning_not_tested_voices)
        warningBottomView = warningView(R.string.warning_big_voice_files)

        adapter = VoiceListAdapter(
            onDownload = ::startDownload,
            onCancel = ::cancelDownload,
            onRetry = ::startDownload,
            onDelete = ::confirmDelete,
            onPreview = ::preview,
            onSetActive = ::setActive,
            onSampleClick = ::toggleSample,
            onRowClick = ::openRow
        )
        recycler = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@VoiceListActivity)
            adapter = this@VoiceListActivity.adapter
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        emptyView = TextView(this).apply {
            text = getString(
                if (languageCode != null) R.string.no_voices_available
                else R.string.voice_list_empty
            )
            textSize = 16f
            visibility = View.GONE
        }

        root.addView(header)
        root.addView(statusView)
        if (languageCode == null) {
            root.addView(filterRow())
            root.addView(searchField())
        }
        root.addView(warningTopView)
        root.addView(recycler)
        root.addView(warningBottomView)
        root.addView(emptyView)
    }

    private fun warningView(textRes: Int): TextView = TextView(this).apply {
        text = getString(textRes)
        textSize = 14f
        setPadding(0, dp(8), 0, dp(8))
        visibility = View.GONE
    }

    private fun filterRow(): RadioGroup {
        val filters = RadioGroup(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val allId = View.generateViewId()
        val installedId = View.generateViewId()
        val availableId = View.generateViewId()
        filters.addView(filterButton(allId, R.string.voice_filter_all))
        filters.addView(filterButton(installedId, R.string.voice_filter_installed))
        filters.addView(filterButton(availableId, R.string.voice_filter_available))
        filters.check(allId)
        filters.setOnCheckedChangeListener { _, checkedId ->
            filterMode = when (checkedId) {
                installedId -> VoiceFilterMode.INSTALLED
                availableId -> VoiceFilterMode.AVAILABLE
                else -> VoiceFilterMode.ALL
            }
            applyFilter()
        }
        return filters
    }

    private fun searchField(): EditText = EditText(this).apply {
        hint = getString(R.string.voice_search_hint)
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString() ?: ""
                applyFilter()
            }
        })
    }

    private fun filterButton(id: Int, textRes: Int): RadioButton =
        RadioButton(this).apply {
            this.id = id
            text = getString(textRes)
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // ------------------------------------------------------------------
    // Catalog + filtering
    // ------------------------------------------------------------------

    /**
     * Loads the catalog off the main thread. [quiet] is the re-read on
     * return to the screen: no status line, and a failure keeps the
     * list already shown.
     */
    private fun loadCatalog(forceRefresh: Boolean, quiet: Boolean = false) {
        if (catalogLoading) return
        catalogLoading = true
        if (!quiet) statusView.text = getString(R.string.voice_list_loading_catalog)
        Thread {
            try {
                val entries = manager.fetchCatalog(forceRefresh)
                runOnUiThread {
                    catalogLoading = false
                    if (isDestroyed) return@runOnUiThread
                    allEntries = entries
                    installedKeys = manager.installedKeys()
                    languageCode?.let { code ->
                        val name = VoiceGroups.displayName(code, entries)
                        titleView.text = name
                        title = name
                    }
                    followRunningDownloads()
                    applyFilter()
                    openLinkedVoice()
                }
            } catch (e: Exception) {
                Log.w(TAG, "catalog load failed", e)
                runOnUiThread {
                    catalogLoading = false
                    if (quiet || isDestroyed) return@runOnUiThread
                    val msg = getString(
                        R.string.voice_list_catalog_error, e.message ?: "?"
                    )
                    statusView.text = msg
                    root.announceForAccessibility(msg)
                }
            }
        }.apply { isDaemon = true; start() }
    }

    /**
     * Picks up downloads that were started before this screen was
     * opened (it was left and reopened, or a link opened it again):
     * their rows show progress here, and they are not started twice.
     */
    private fun followRunningDownloads() {
        for (entry in allEntries) {
            if (rowState[entry.key]?.state == RowDownloadState.DOWNLOADING) continue
            if (manager.isDownloading(entry.key) && manager.attach(entry.key, downloadListener)) {
                rowState[entry.key] = RowOverlay(RowDownloadState.DOWNLOADING, 0, null)
            }
        }
    }

    /** The rows currently shown, in order. */
    private fun visibleEntries(): List<VoiceCatalogEntry> {
        val code = languageCode
        return if (code != null) {
            VoiceListFilter.voicesForLanguage(allEntries, code)
        } else {
            VoiceListFilter.filter(allEntries, installedKeys, filterMode, query)
        }
    }

    // ------------------------------------------------------------------
    // Links (inkvoices://open?voice=...&callback=...)
    // ------------------------------------------------------------------

    /**
     * Acts on the voice a link asked for, once, when the catalog is
     * there: scrolls to it, and downloads it unless it is installed.
     * An unknown key is ignored.
     */
    private fun openLinkedVoice() {
        val key = linkVoiceKey ?: return
        linkVoiceKey = null
        val entry = allEntries.firstOrNull { it.key == key }
        if (entry == null) {
            pendingCallback = null
            return
        }
        val index = visibleEntries().indexOfFirst { it.key == key }
        if (index >= 0) {
            (recycler.layoutManager as? LinearLayoutManager)
                ?.scrollToPositionWithOffset(index, 0)
        }
        if (manager.isInstalled(entry)) {
            returnToCaller(entry)
        } else if (!manager.isDownloading(entry.key)) {
            startDownload(entry)
        }
        // Already downloading: followRunningDownloads() took it over,
        // and its completion returns to the caller.
    }

    /**
     * Opens the calling app's callback link for [entry], now installed,
     * with `voice=<catalog key>` and `id=<system voice name>` added.
     * Does nothing when no callback is waiting for this voice.
     */
    private fun returnToCaller(entry: VoiceCatalogEntry) {
        val callback = pendingCallback?.takeIf { it.voiceKey == entry.key } ?: return
        pendingCallback = null
        val url = VoiceLinks.callbackUrl(
            callback.url, entry.key, entry.systemVoiceName(callback.language)
        )
        try {
            // Through the application: the download may finish after
            // this screen was left.
            applicationContext.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            Log.w(TAG, "no app answers the callback link", e)
        }
    }

    /** A failed or cancelled download never opens the callback. */
    private fun dropCallback(key: String) {
        if (pendingCallback?.voiceKey == key) pendingCallback = null
    }

    private fun applyFilter() {
        val code = languageCode
        val filtered = visibleEntries()
        // The active voice may be one voice of a pack; rows are models.
        val active = prefs.activeModelName
        // Sizes follow the Voice format setting (read at bind time, so a
        // change in Settings shows as soon as the user returns here).
        val format = VoiceFormatStore(this).current
        val streaming = StreamingVoicesStore(this).enabled
        adapter.submitList(filtered.map { entry ->
            val overlay = rowState[entry.key]
            VoiceRow(
                entry = entry,
                isInstalled = entry.key in installedKeys,
                isActive = entry.key == active,
                displaySizeBytes = entry.effectiveTotalSizeBytes(format, streaming),
                // A pack names its voices, this language's first.
                speakerLines = entry.speakerLines(code),
                downloadState = overlay?.state ?: RowDownloadState.IDLE,
                progressPercent = overlay?.percent ?: 0,
                errorMessage = overlay?.error,
                sampleState = if (entry.key == sampleKey) sampleState
                    else RowSampleState.IDLE
            )
        })
        val empty = filtered.isEmpty() && allEntries.isNotEmpty()
        emptyView.visibility = if (empty) View.VISIBLE else View.GONE
        recycler.visibility = if (empty) View.GONE else View.VISIBLE
        // Language mode: warnings frame the voices; with no voices
        // the screen shows just the empty text.
        val warnings = if (code != null && filtered.isNotEmpty()) View.VISIBLE else View.GONE
        warningTopView.visibility = warnings
        warningBottomView.visibility = warnings
        statusView.text = if (code != null) {
            ""
        } else {
            getString(
                R.string.voice_list_status,
                allEntries.size,
                allEntries.map { it.languageEnglish }.distinct().size,
                installedKeys.size
            )
        }
    }

    /** Installed rows open the voice detail; other rows are action-only. */
    private fun openRow(entry: VoiceCatalogEntry) {
        if (entry.key !in installedKeys) return
        try {
            startActivity(
                Intent(VoiceListContract.ACTION_VOICE_DETAIL)
                    // Kept inside this app: the original Piper app
                    // declares the same action.
                    .setPackage(packageName)
                    .putExtra(VoiceListContract.EXTRA_VOICE_NAME, entry.key)
            )
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "voice detail screen not available", e)
        }
    }

    // ------------------------------------------------------------------
    // Downloads
    // ------------------------------------------------------------------

    private val downloadListener = object : VoiceDownloadManager.Listener {
        private val lastPercent = mutableMapOf<String, Int>()

        override fun onProgress(entry: VoiceCatalogEntry, bytesDownloaded: Long, totalBytes: Long) {
            val pct = DownloadProgress.percent(bytesDownloaded, totalBytes)
            if (lastPercent[entry.key] == pct) return
            lastPercent[entry.key] = pct
            rowState[entry.key] = RowOverlay(RowDownloadState.DOWNLOADING, pct, null)
            adapter.updateRow(entry.key) {
                it.copy(downloadState = RowDownloadState.DOWNLOADING, progressPercent = pct)
            }
        }

        override fun onComplete(entry: VoiceCatalogEntry) {
            lastPercent.remove(entry.key)
            rowState.remove(entry.key)
            installedKeys = manager.installedKeys()
            if (prefs.activeVoiceName == null) {
                prefs.activeVoiceName = entry.key
            }
            applyFilter()
            root.announceForAccessibility(
                getString(R.string.voice_download_done_announcement, entry.baseTitle)
            )
            returnToCaller(entry)
        }

        override fun onError(entry: VoiceCatalogEntry, message: String) {
            lastPercent.remove(entry.key)
            dropCallback(entry.key)
            rowState[entry.key] = RowOverlay(RowDownloadState.FAILED, 0, message)
            applyFilter()
            root.announceForAccessibility(
                getString(
                    R.string.voice_download_error_announcement,
                    entry.baseTitle, message
                )
            )
        }
    }

    private fun startDownload(entry: VoiceCatalogEntry) {
        rowState[entry.key] = RowOverlay(RowDownloadState.DOWNLOADING, 0, null)
        applyFilter()
        if (!manager.download(entry, downloadListener)) {
            // Already installed or already downloading; re-sync the row.
            rowState.remove(entry.key)
            applyFilter()
        }
    }

    private fun cancelDownload(entry: VoiceCatalogEntry) {
        manager.cancel(entry.key)
        dropCallback(entry.key)
        rowState.remove(entry.key)
        applyFilter()
    }

    private fun confirmDelete(entry: VoiceCatalogEntry) {
        AlertDialog.Builder(this)
            .setTitle(R.string.voice_delete_title)
            .setMessage(getString(R.string.voice_delete_message, entry.baseTitle))
            .setPositiveButton(R.string.voice_delete_confirm) { _, _ -> deleteVoice(entry) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun deleteVoice(entry: VoiceCatalogEntry) {
        Thread {
            val ok = manager.delete(entry.key)
            runOnUiThread {
                if (!ok) return@runOnUiThread
                installedKeys = manager.installedKeys()
                rowState.remove(entry.key)
                applyFilter()
                root.announceForAccessibility(
                    getString(R.string.voice_deleted_announcement, entry.baseTitle)
                )
            }
        }.apply { isDaemon = true; start() }
    }

    private fun setActive(entry: VoiceCatalogEntry) {
        prefs.activeVoiceName = entry.key
        applyFilter()
        root.announceForAccessibility(
            getString(R.string.voice_set_active_announcement, entry.baseTitle)
        )
    }

    // ------------------------------------------------------------------
    // Streamed samples for not-installed voices
    // ------------------------------------------------------------------

    /** Play sample toggles: tapping the playing row's Stop ends it. */
    private fun toggleSample(entry: VoiceCatalogEntry) {
        if (sampleKey == entry.key && sampleState != RowSampleState.IDLE) {
            stopSample()
            applyFilter()
        } else {
            playSample(entry)
        }
    }

    private fun playSample(entry: VoiceCatalogEntry) {
        stopPreview()
        stopSample()
        sampleKey = entry.key
        sampleState = RowSampleState.LOADING
        sampleFallbackTried = false
        statusView.text = getString(R.string.voice_sample_loading)
        applyFilter()
        startSamplePlayer(entry, entry.sampleUrl)
    }

    private fun startSamplePlayer(entry: VoiceCatalogEntry, url: String) {
        val mp = MediaPlayer()
        samplePlayer = mp
        try {
            mp.setDataSource(url)
        } catch (e: Exception) {
            onSampleError(entry, e.message ?: "cannot open sample")
            return
        }
        mp.setOnPreparedListener { player ->
            if (sampleKey != entry.key) return@setOnPreparedListener
            sampleState = RowSampleState.PLAYING
            statusView.text =
                getString(R.string.voice_sample_playing, entry.baseTitle)
            adapter.updateRow(entry.key) { it.copy(sampleState = sampleState) }
            player.start()
        }
        mp.setOnCompletionListener {
            if (sampleKey == entry.key) {
                stopSample()
                applyFilter()
            }
        }
        mp.setOnErrorListener { _, what, extra ->
            Log.w(TAG, "sample failed for ${entry.key}: what=$what extra=$extra")
            onSampleError(entry, "media error $what/$extra")
            true
        }
        mp.prepareAsync()
    }

    private fun onSampleError(entry: VoiceCatalogEntry, message: String) {
        if (sampleKey != entry.key) return
        // Our hosted sample may be missing; retry once with the community
        // sample.
        if (!sampleFallbackTried) {
            sampleFallbackTried = true
            releaseSamplePlayer()
            startSamplePlayer(entry, entry.fallbackSampleUrl)
            return
        }
        stopSample()
        applyFilter()
        val msg = getString(R.string.voice_sample_error_announcement, message)
        root.announceForAccessibility(msg)
    }

    private fun stopSample() {
        releaseSamplePlayer()
        sampleKey = null
        sampleState = RowSampleState.IDLE
        sampleFallbackTried = false
    }

    private fun releaseSamplePlayer() {
        val mp = samplePlayer ?: return
        samplePlayer = null
        try {
            mp.stop()
        } catch (_: Exception) {
        }
        mp.release()
    }

    // ------------------------------------------------------------------
    // Preview through :piper-player
    // ------------------------------------------------------------------

    private fun preview(entry: VoiceCatalogEntry) {
        stopSample()
        stopPreview()
        val model = File(voicesDir, entry.modelFileName)
        // Installed means a model file OR a complete split pair: a
        // streaming download stores no model file, and the engine
        // loads the pair from the model path's stem.
        if (!model.isFile && !FileVoiceStore.hasCompleteSplitPair(voicesDir, entry.key)) {
            val msg = getString(R.string.voice_preview_error_announcement, "not installed")
            root.announceForAccessibility(msg)
            return
        }
        statusView.text = getString(R.string.voice_preview_loading)
        val thread = Thread {
            var engine: PiperEngine? = null
            try {
                // First preview stages espeak-ng-data (~25 MB); later ones reuse it.
                val espeakDir = EspeakDataInstaller.ensure(this@VoiceListActivity)
                val config = File(voicesDir, entry.configFileName).takeIf { it.isFile }
                engine = PiperEngine(
                    PiperCreateOptions(
                        modelPath = model.absolutePath,
                        configPath = config?.absolutePath,
                        espeakDataPath = espeakDir?.takeIf { it.isDirectory }?.absolutePath
                    ),
                    filesDir
                )
                previewEngine = engine
                val text = PreviewSamples.sampleTextFor(resources, entry.languageCode)
                runOnUiThread {
                    statusView.text =
                        getString(R.string.voice_preview_playing, entry.baseTitle)
                }
                // Async: the player owns its worker thread; the engine must
                // stay open until stopPreview() closes it.
                player.play(engine, text, 1.0f)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                closeQuietly(engine)
            } catch (e: Exception) {
                Log.w(TAG, "preview failed: ${entry.key}", e)
                closeQuietly(engine)
                runOnUiThread {
                    val msg = getString(
                        R.string.voice_preview_error_announcement, e.message ?: "?"
                    )
                    root.announceForAccessibility(msg)
                }
            }
        }
        previewThread = thread
        thread.isDaemon = true
        thread.start()
    }

    private fun stopPreview() {
        previewThread?.interrupt()
        previewThread = null
        try {
            player.stop()
        } catch (_: Exception) {
        }
        closeQuietly(previewEngine)
        previewEngine = null
    }

    private fun closeQuietly(engine: PiperEngine?) {
        try {
            engine?.close()
        } catch (_: Exception) {
        }
    }

    private data class PendingCallback(
        val voiceKey: String,
        val url: String,
        val language: String?
    )

    private data class RowOverlay(
        val state: RowDownloadState,
        val percent: Int,
        val error: String?
    )

    companion object {
        /** The group to show in language mode (see class doc). */
        const val EXTRA_LANGUAGE_CODE = "language_code"

        /** Catalog key of the voice a link asked for (see class doc). */
        const val EXTRA_VOICE_KEY = "link_voice_key"

        /** The link to open once that voice is installed. */
        const val EXTRA_CALLBACK = "link_callback"

        /** The link's `L` value, as sent. */
        const val EXTRA_LINK_LANGUAGE = "link_language"
        private const val TAG = "VoiceListActivity"
    }
}
