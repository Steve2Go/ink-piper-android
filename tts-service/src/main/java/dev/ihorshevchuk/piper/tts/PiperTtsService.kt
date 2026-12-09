package dev.ihorshevchuk.piper.tts

import android.media.AudioFormat
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import android.util.Log
import dev.ihorshevchuk.piper.engine.PiperCreateOptions
import dev.ihorshevchuk.piper.engine.PiperEngine
import dev.ihorshevchuk.piper.utils.SpeedCurve
import dev.ihorshevchuk.piper.utils.SpeechMarkerType
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Android system TTS engine backed by our native piper1-gpl core.
 *
 * Manifest requirements (declared in this module's AndroidManifest.xml, merged
 * into the app): BIND_TEXT_TO_SPEECH_SERVICE permission, TTS_SERVICE
 * intent-filter, and the android.speech.tts meta-data pointing at tts_engine.xml.
 *
 * Threading: the framework calls onSynthesizeText on a binder thread.
 * PiperEngine serializes native calls on its own engine thread, and all
 * engine access here is additionally guarded by [engineLock] so voice
 * switches never race synthesis. onStop never takes the lock - it only
 * flips [stopRequested] and pokes the engine's own cancel flag, so a stop
 * request is honored between sentences and between audio chunks.
 */
class PiperTtsService : TextToSpeechService() {

    private val engineLock = Any()

    @Volatile
    private var engine: PiperEngine? = null
    private var loadedVoiceName: String? = null

    /**
     * Native sample rate of the loaded voice, read from its config JSON at
     * load time. callback.start() must be told the real rate: the engine's
     * currentSampleRate is only updated once synthesis produces audio, so
     * on the first utterance it would still hold the previous voice's rate
     * (or the 22050 default).
     */
    private var loadedSampleRate: Int = VoiceSampleRate.DEFAULT

    @Volatile
    private var currentLocale: Locale = Locale.getDefault()
    private val stopRequested = AtomicBoolean(false)

    @Volatile
    private var espeakDataDir: File? = null

    private lateinit var voiceStore: VoiceStore
    private lateinit var voicePrefs: VoicePrefs
    private var preloadThread: Thread? = null

    override fun onCreate() {
        super.onCreate()
        // Cheap on the main thread: no I/O beyond SharedPreferences.
        voiceStore = FileVoiceStore(File(filesDir, "voices").apply { mkdirs() })
        voicePrefs = VoicePrefs(this)

        // Heavy work - espeak-ng data staging (~25 MB first run) and voice
        // model load - stays off the main thread. onSynthesizeText loads
        // synchronously under engineLock if the preload hasn't finished.
        preloadThread = thread(name = "piper-tts-preload", isDaemon = true) {
            try {
                espeakDataDir = EspeakDataInstaller.ensure(this@PiperTtsService)
                val preferred = voicePrefs.activeVoiceName
                val voice = preferred?.let { voiceStore.findSystemVoice(it) }
                    ?: voiceStore.listSystemVoices().firstOrNull()
                if (voice != null) {
                    synchronized(engineLock) { engineFor(voice) }
                    Log.i(TAG, "preloaded voice ${voice.name}")
                } else {
                    Log.i(TAG, "no voices installed yet; service will report per-request")
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (e: Exception) {
                Log.w(TAG, "voice preload failed", e)
            }
        }
        Log.i(TAG, "PiperTtsService created")
    }

    // ------------------------------------------------------------------
    // Synthesis
    // ------------------------------------------------------------------

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        stopRequested.set(false)
        val text = request.charSequenceText?.toString().orEmpty()
        if (text.isBlank()) {
            callback.done()
            return
        }
        try {
            val installed = voiceStore.listSystemVoices()
            val voice = VoiceResolver.resolve(
                installed = installed,
                requestVoiceName = request.voiceName?.takeIf { it.isNotEmpty() },
                language = LanguageNormalizer.normalizeLanguage(request.language ?: ""),
                country = LanguageNormalizer.normalizeCountry(request.country ?: ""),
                preferredVoiceName = voicePrefs.activeVoiceName
            )
            if (voice == null) {
                Log.w(TAG, "onSynthesizeText: no voices installed")
                reportError(callback, TextToSpeech.ERROR_NOT_INSTALLED_YET)
                return
            }

            // Speed mapping: the 17-point curve + 2.2x sibilant clamp,
            // never the naive 1/rate.
            // A voice with a pace correction is that much faster again.
            val lengthScale = SpeedCurve.lengthScaleForAndroidSpeechRate(request.speechRate) / voice.pace
            Log.i(TAG, "synthesize ${text.length} chars voice=${voice.name} " +
                "speechRate=${request.speechRate} lengthScale=$lengthScale")

            synchronized(engineLock) {
                if (stopRequested.get()) {
                    callback.done()
                    return
                }
                val eng = engineFor(voice)
                if (eng == null) {
                    reportError(callback, TextToSpeech.ERROR_SYNTHESIS)
                    return
                }
                val sampleRate = loadedSampleRate
                if (callback.start(sampleRate, AudioFormat.ENCODING_PCM_16BIT, 1)
                    != TextToSpeech.SUCCESS
                ) {
                    Log.w(TAG, "synthesis callback refused start")
                    reportError(callback, TextToSpeech.ERROR_SYNTHESIS)
                    return
                }
                val defaults = eng.defaultSynthesizeOptions()
                val options = defaults.copy(
                    lengthScale = lengthScale,
                    // The defaults are the model's own settings.
                    noiseScale = defaults.noiseScale * voice.intonation,
                    noiseWScale = defaults.noiseWScale * voice.rhythm,
                    // A pack speaker is its own system voice: same
                    // loaded model, its own speaker id.
                    speakerId = voice.speakerId ?: defaults.speakerId
                )
                val chunkLimit = callback.maxBufferSize.takeIf { it > 0 } ?: 8192
                var streaming = true
                // PiperEngine.synthesize splits into sentences internally
                // (piper-utils SentenceSplitter) and
                // skips a failed sentence instead of aborting the utterance.
                // Each sentence's audio is held until its word positions
                // arrive (straight after its last sample), so the positions
                // can be given to the framework BEFORE the audio. Writing
                // audio blocks until the listener has nearly caught up, so
                // positions sent after it would all arrive late and in a
                // burst, and a reading app's underline would jump a sentence
                // at a time instead of following each word.
                val pending = ArrayList<FloatArray>()
                fun writePending() {
                    for (samples in pending) {
                        if (!streaming || stopRequested.get() || !callback.hasStarted()) break
                        val pcm = PcmConverter.floatToPcm16Bytes(samples, voice.gain)
                        var offset = 0
                        while (offset < pcm.size && !stopRequested.get() && callback.hasStarted()) {
                            val n = minOf(chunkLimit, pcm.size - offset)
                            if (callback.audioAvailable(pcm, offset, n) != TextToSpeech.SUCCESS) {
                                streaming = false
                                break
                            }
                            offset += n
                        }
                    }
                    pending.clear()
                }
                eng.synthesize(text, options, onSamples = { samples ->
                    if (!streaming || stopRequested.get() || !callback.hasStarted()) return@synthesize
                    pending.add(samples)
                }, onMarkers = { markers ->
                    if (!streaming || stopRequested.get() || !callback.hasStarted()) return@synthesize
                    // A marker's byte offset counts float32 samples from the
                    // start of the utterance; the framework wants frames.
                    for (marker in markers) {
                        if (marker.type != SpeechMarkerType.WORD) continue
                        val start = marker.range.location
                        val end = start + marker.range.length
                        if (start < 0 || end > text.length || end <= start) continue
                        callback.rangeStart(marker.byteOffset / 4, start, end)
                    }
                    writePending()
                })
                // Audio with no word positions after it (a pause, or a
                // sentence the engine could not place in the text).
                writePending()
                callback.done()
            }
        } catch (e: Exception) {
            Log.e(TAG, "onSynthesizeText failed", e)
            try {
                // The framework only dispatches the error once done() is
                // called; returning after error() alone looks like a
                // successful empty utterance to the client.
                reportError(callback, TextToSpeech.ERROR_SYNTHESIS)
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Reports a synthesis failure the way the framework expects: error()
     * followed by done(). espeak-ng's Android port fixed this exact bug in
     * 2026 - without the done(), clients see onDone and never onError.
     */
    private fun reportError(callback: SynthesisCallback, errorCode: Int) {
        callback.error(errorCode)
        callback.done()
    }

    override fun onStop() {
        // Prompt: no locks. The synthesis loop checks this between chunks
        // and sentences; the engine's own cancel flag stops it between
        // sentences even mid-utterance.
        stopRequested.set(true)
        engine?.cancel()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // PiperEngine.onTrimMemory never blocks: it queues the release /
        // recreate work on the engine thread behind any in-flight synthesis.
        // The volatile read is enough; a null or closed engine is a no-op.
        engine?.onTrimMemory(level)
    }

    override fun onDestroy() {
        stopRequested.set(true)
        preloadThread?.interrupt()
        synchronized(engineLock) {
            try {
                engine?.close()
            } catch (_: Exception) {
            }
            engine = null
            loadedVoiceName = null
            loadedSampleRate = VoiceSampleRate.DEFAULT
        }
        super.onDestroy()
        Log.i(TAG, "PiperTtsService destroyed")
    }

    /**
     * Returns the engine with [voice]'s model loaded, loading it on first
     * use or when the requested voice needs another model. The speakers of
     * a pack share their model, so switching between them never reloads.
     * Must be called holding [engineLock].
     */
    private fun engineFor(voice: VoiceInfo): PiperEngine? {
        engine?.let {
            if (loadedVoiceName == voice.modelName) {
                currentLocale = voice.locale
                return it
            }
        }
        return try {
            try {
                engine?.close()
            } catch (_: Exception) {
            }
            val options = PiperCreateOptions(
                modelPath = voice.modelFile.absolutePath,
                // null configPath -> native uses modelPath + ".json".
                configPath = voice.configFile?.absolutePath,
                espeakDataPath = espeakDataDir?.takeIf { it.isDirectory }?.absolutePath
            )
            val loadStartMs = android.os.SystemClock.elapsedRealtime()
            PiperEngine(options, filesDir).also {
                val loadMs = android.os.SystemClock.elapsedRealtime() - loadStartMs
                engine = it
                loadedVoiceName = voice.modelName
                loadedSampleRate = VoiceSampleRate.fromConfig(voice.configFile)
                currentLocale = voice.locale
                Log.i(TAG, "loaded voice ${voice.name} in ${loadMs}ms " +
                    "(native ${PiperEngine.version()})")
            }
        } catch (e: Exception) {
            Log.e(TAG, "failed to load voice ${voice.name}", e)
            engine = null
            loadedVoiceName = null
            loadedSampleRate = VoiceSampleRate.DEFAULT
            null
        }
    }

    // ------------------------------------------------------------------
    // Languages and voices
    // ------------------------------------------------------------------

    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int {
        if (lang.isNullOrBlank()) return TextToSpeech.LANG_NOT_SUPPORTED
        val normLang = LanguageNormalizer.normalizeLanguage(lang)
        val normCountry = LanguageNormalizer.normalizeCountry(country ?: "")

        val voices = try {
            voiceStore.listSystemVoices()
        } catch (e: Exception) {
            Log.w(TAG, "onIsLanguageAvailable: voice listing failed", e)
            emptyList()
        }
        // No voices installed yet: still claim availability so the engine
        // stays selectable in system TTS settings. Synthesis will report
        // NOT_INSTALLED_YET per request until the download manager lands.
        if (voices.isEmpty()) return TextToSpeech.LANG_AVAILABLE

        val exact = voices.any {
            it.locale.language == normLang &&
                (normCountry.isEmpty() || it.locale.country.equals(normCountry, ignoreCase = true))
        }
        if (exact) return TextToSpeech.LANG_COUNTRY_AVAILABLE
        val langOnly = voices.any { it.locale.language == normLang }
        return if (langOnly) TextToSpeech.LANG_AVAILABLE
        else TextToSpeech.LANG_NOT_SUPPORTED
    }

    override fun onGetLanguage(): Array<String> {
        val l = currentLocale
        return arrayOf(l.language, l.country, l.variant)
    }

    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int {
        val availability = onIsLanguageAvailable(lang, country, variant)
        if (availability == TextToSpeech.LANG_NOT_SUPPORTED) {
            return TextToSpeech.LANG_NOT_SUPPORTED
        }
        // Record the request, but do NOT load the model here: the framework
        // calls this on the binder thread during service probing, and a
        // model load would block it. The voice is loaded on the synthesis
        // path (or the background preload) under engineLock.
        currentLocale = Locale(
            LanguageNormalizer.normalizeLanguage(lang ?: "en"),
            LanguageNormalizer.normalizeCountry(country ?: ""),
            variant ?: ""
        )
        return availability
    }

    /**
     * The framework's default treats a voice name as a language tag and
     * rejects anything else, so `TextToSpeech.setVoice()` would fail for
     * every Piper voice ("en_GB-cori-medium", "en_GB-vctk-medium#p264").
     * A name is valid when that voice is installed.
     */
    override fun onIsValidVoiceName(voiceName: String?): Int {
        if (voiceName.isNullOrEmpty()) return TextToSpeech.ERROR
        return try {
            if (voiceStore.findSystemVoice(voiceName) != null) TextToSpeech.SUCCESS
            else TextToSpeech.ERROR
        } catch (e: Exception) {
            Log.w(TAG, "onIsValidVoiceName failed for $voiceName", e)
            TextToSpeech.ERROR
        }
    }

    override fun onLoadVoice(voiceName: String): Int {
        val voice = try {
            voiceStore.findSystemVoice(voiceName)
        } catch (e: Exception) {
            Log.w(TAG, "onLoadVoice: voice listing failed", e)
            null
        } ?: return TextToSpeech.ERROR
        return try {
            synchronized(engineLock) { engineFor(voice) }
                ?: return TextToSpeech.ERROR
            voicePrefs.activeVoiceName = voice.name
            TextToSpeech.SUCCESS
        } catch (e: Exception) {
            Log.e(TAG, "onLoadVoice failed for $voiceName", e)
            TextToSpeech.ERROR
        }
    }

    override fun onGetVoices(): List<Voice> {
        return try {
            voiceStore.listSystemVoices().map { v ->
                Voice(
                    v.name,
                    v.locale,
                    qualityForVoiceName(v.modelName),
                    Voice.LATENCY_NORMAL,
                    false,
                    setOf(FEATURE_PIPER_VOICE)
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "onGetVoices failed", e)
            emptyList()
        }
    }

    override fun onGetDefaultVoiceNameFor(lang: String, country: String, variant: String): String {
        val normLang = LanguageNormalizer.normalizeLanguage(lang)
        val normCountry = LanguageNormalizer.normalizeCountry(country)
        return try {
            val voices = voiceStore.listSystemVoices()
            voices.find {
                it.locale.language == normLang && normCountry.isNotEmpty() &&
                    it.locale.country.equals(normCountry, ignoreCase = true)
            }?.name
                ?: voices.find { it.locale.language == normLang }?.name
                ?: ""
        } catch (e: Exception) {
            Log.w(TAG, "onGetDefaultVoiceNameFor failed", e)
            ""
        }
    }

    override fun onGetFeaturesForLanguage(lang: String, country: String, variant: String): Set<String> {
        // Advertise fully-offline synthesis so clients asking the framework
        // whether an engine can synthesize without a network get an answer.
        return setOf(TextToSpeech.Engine.KEY_FEATURE_EMBEDDED_SYNTHESIS)
    }

    companion object {
        private const val TAG = "PiperTtsService"
        private const val FEATURE_PIPER_VOICE = "piperVoice"

        internal fun qualityForVoiceName(name: String): Int {
            val lower = name.lowercase()
            return when {
                lower.contains("-x_low") -> Voice.QUALITY_VERY_LOW
                lower.contains("-low") -> Voice.QUALITY_LOW
                lower.contains("-high") -> Voice.QUALITY_VERY_HIGH
                else -> Voice.QUALITY_NORMAL
            }
        }
    }
}
