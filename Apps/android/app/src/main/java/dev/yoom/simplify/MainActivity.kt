package dev.yoom.simplify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.yoom.simplify.wide.ScreenRoot

class MainActivity : ComponentActivity() {
    private val phone get() = (application as SimplifyApplication).phone

    /** Midnight or a new time zone while the app is in front (iOS `NSCalendarDayChanged`, `NSSystemTimeZoneDidChange`). */
    private val clock = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = phone.clockChanged()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Screenshots: `am start -S -n dev.yoom.simplify/.MainActivity --es SIMPLIFY_SAMPLE 1 --es SIMPLIFY_SHOT memo` (debug only).
        if (BuildConfig.DEBUG && intent.hasExtra("SIMPLIFY_SAMPLE")) {
            (application as SimplifyApplication).sampleShot = intent.getStringExtra("SIMPLIFY_SHOT") ?: "month"
        }
        // Reopened from Recents, the task's first intent comes again; its link was taken then.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) takeLink(intent)
        enableEdgeToEdge()
        // The Mac screen from WIDE_MIN_WIDTH (the Fold unfolded in landscape), the phone's below it.
        setContent { ScreenRoot(phone) }
        dev.yoom.simplify.widget.SimplifyWidgets.publishPreviews(this)
    }

    /** A widget or another app opened `simplify://…` with the app already running (`singleTask`). */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeLink(intent)
    }

    private fun takeLink(intent: Intent) {
        intent.data?.takeIf { it.scheme == "simplify" }?.let { phone.link = it.toString() }
    }

    // uiMode is handled here (`configChanges`): Compose follows the night mode itself; the bars' icons are set again.
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        enableEdgeToEdge()
    }

    override fun onResume() {
        super.onResume()
        registerReceiver(clock, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        })
        phone.resumed()
    }

    override fun onPause() {
        unregisterReceiver(clock)
        phone.paused()
        super.onPause()
    }
}
