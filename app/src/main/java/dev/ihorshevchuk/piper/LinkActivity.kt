package dev.ihorshevchuk.piper

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Receives `inkvoices://open` links from other apps and hands them to
 * the main screen.
 *
 * It exists so a link always lands in this app's own task, on the one
 * main screen: the hand-over brings that task forward and delivers the
 * link to the main screen already there (closing any list above it),
 * or starts the app when it is not running. Declaring the link on the
 * main screen directly would instead open a second copy of it inside
 * the calling app's task. Shows nothing itself.
 */
class LinkActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent?.data
        startActivity(
            Intent(this, MainActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setData(link)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
        )
        finish()
    }
}
