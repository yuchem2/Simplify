package dev.yoom.simplify.wide

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.style

/** A part of the wide screen still to come (A4-a/b/c): its name in a dashed-looking soft box. Remove with the last one. */
@Composable
fun Placeholder(label: String, modifier: Modifier = Modifier) {
    val c = Ink.colors
    Text(label, modifier.border(Metrics.line, c.shade).padding(Metrics.spaceM), style = TextStyleToken.meta.style, color = c.inkSoft)
}
