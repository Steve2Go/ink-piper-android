package dev.ihorshevchuk.piper.voicedownload

import android.content.Context
import android.content.Intent

/**
 * InkReader, the reading app these voices are installed for. The voice
 * screens offer a way back to it when it is installed. Its package is
 * declared in this module's manifest `<queries>`, which is what lets
 * the launch intent be found on Android 11 and later.
 */
object InkReaderApp {
    const val PACKAGE = "org.inkreader.app"

    /** Not translated: it is the app's name. */
    const val NAME = "InkReader"

    /** The intent that opens InkReader, or null when it is not installed. */
    fun launchIntent(context: Context): Intent? =
        try {
            context.packageManager.getLaunchIntentForPackage(PACKAGE)
        } catch (_: Exception) {
            null
        }

    /** Opens InkReader; false when it is not installed or cannot be opened. */
    fun open(context: Context): Boolean {
        val intent = launchIntent(context) ?: return false
        return try {
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}
