package dev.yoom.simplify

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.phone.PhoneRoot

class MainActivity : ComponentActivity() {
    private val phone get() = (application as SimplifyApplication).phone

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
        phone.resumed()
    }

    override fun onPause() {
        phone.paused()
        super.onPause()
    }
}

/** From this width the Mac screen is shown (iOS ScreenRoot / MainView.minWidth). */
val WIDE_MIN_WIDTH = 790.dp
