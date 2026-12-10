package dev.yoom.simplify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.phone.PhoneRoot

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
        enableEdgeToEdge()
        // A4 brings the Mac screen from WIDE_MIN_WIDTH; until then the phone screen at every width.
        setContent { PhoneRoot(phone) }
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

/** From this width the Mac screen is shown (iOS ScreenRoot / MainView.minWidth). */
val WIDE_MIN_WIDTH = 790.dp
