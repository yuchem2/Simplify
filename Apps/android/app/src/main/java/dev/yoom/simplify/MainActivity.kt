package dev.yoom.simplify

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A2: the check screen stands in until A3 brings the real ones.
        setContent { MaterialTheme { CheckScreen() } }
    }
}

/** From this width the Mac screen is shown (iOS ScreenRoot / MainView.minWidth). */
val WIDE_MIN_WIDTH = 790.dp
