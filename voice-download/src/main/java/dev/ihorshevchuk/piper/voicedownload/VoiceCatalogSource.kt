package dev.ihorshevchuk.piper.voicedownload

/**
 * Where a voice catalog lives: the voices.json URL and the base URL that
 * file paths inside it resolve against.
 *
 * DEFAULT is this app's curated list (built by the Apple twin's
 * `Scripts/curate_voices.py`, published in its repository) over the
 * model files of Ihor Shevchuk's fp16-quantized catalog. A voice hosted
 * elsewhere names its own addresses in the catalog (`file_urls`).
 */
data class VoiceCatalogSource(
    val catalogUrl: String,
    val filesBaseUrl: String
) {
    companion object {
        val DEFAULT = VoiceCatalogSource(
            catalogUrl = "https://raw.githubusercontent.com/Steve2Go/ink-piper/main/voices.json",
            filesBaseUrl = "https://huggingface.co/IhorShevchuk/piper1-voices-fp16-quantized/resolve/main/"
        )
    }
}
