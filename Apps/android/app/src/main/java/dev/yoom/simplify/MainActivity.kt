package dev.yoom.simplify

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

// A0 skeleton: shows which screen the width picks (same rule as iOS ScreenRoot / MainView.minWidth).
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val wide = maxWidth >= WIDE_MIN_WIDTH
                    val size = "${maxWidth.value.toInt()} × ${maxHeight.value.toInt()} dp"
                    Column(
                        Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(if (wide) "Mac 화면" else "iPhone 화면", style = MaterialTheme.typography.headlineMedium)
                        Text(size)
                    }
                }
            }
        }
    }
}

val WIDE_MIN_WIDTH = 790.dp
