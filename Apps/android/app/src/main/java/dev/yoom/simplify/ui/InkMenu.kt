package dev.yoom.simplify.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.core.design.MarkShape

// The ink menu (Swift's `InkMenu.swift` as the iPad shows it, `InkMenuTouch.swift`): the app's own dropdowns and
// long-press menus, drawn on paper. A floating frame, the pressed line filled with ink, the chosen value ticked,
// details in soft ink on the right, red only for what cannot be undone. A submenu takes the box's place.

/** A swatch before a menu line: a calendar's or label's colour, in its shape when patterns are on. */
data class InkMenuSwatch(val color: Color?, val shape: MarkShape? = null)

/** A line of a menu: something to pick, a small section title, or a rule. */
sealed interface InkMenuEntry {
    /**
     * One line that can be picked. [detail] is soft ink on the right (`11.4`, `11월 1주차`); [checked] is null
     * for a line that is not one of several choices and true for the chosen one (✓); [isDanger] cannot be undone.
     */
    data class Item(
        val title: String,
        val detail: String? = null,
        val swatch: InkMenuSwatch? = null,
        val checked: Boolean? = null,
        val isEnabled: Boolean = true,
        val isDanger: Boolean = false,
        val submenu: List<InkMenuEntry>? = null,
        val action: (() -> Unit)? = null,
    ) : InkMenuEntry {
        /** Takes a tap: enabled, and something happens when it is picked. */
        val isPickable: Boolean get() = isEnabled && (action != null || submenu != null)
    }

    data class Section(val title: String) : InkMenuEntry

    data object Divider : InkMenuEntry

    companion object {
        fun submenu(title: String, entries: List<InkMenuEntry>, isEnabled: Boolean = true): InkMenuEntry =
            Item(title, isEnabled = isEnabled, submenu = entries)
    }
}

/** Line heights (Swift's `InkMenuMetrics`); a finger needs more than the Mac's 26 pt line. */
object InkMenuMetrics {
    val itemHeight = 34.dp
    val sectionHeight = 22.dp
    val dividerHeight = 9.dp
    /** Above the first line and below the last. */
    val padding = Metrics.spaceXs
    val minWidth = 128.dp
}

/**
 * A dropdown ink menu under the composable it is placed in, while [isPresented]; [onDismiss] when it closes
 * (a pick, a tap outside, Back). A picked line's action runs after the menu has gone, so it may open something
 * of its own. [maxItems] makes a long list scroll. For a long-press menu, open it from [Modifier.tapAndHold].
 */
@Composable
fun InkMenu(isPresented: Boolean, onDismiss: () -> Unit, entries: () -> List<InkMenuEntry>, maxItems: Int? = null) {
    // A submenu replaces the lines until the menu closes.
    var shown by remember(isPresented) { mutableStateOf<List<InkMenuEntry>?>(null) }
    InkPopup(isPresented, onDismiss) {
        InkMenuList(shown ?: entries(), maxItems = maxItems) { item ->
            if (item.submenu != null) shown = item.submenu else {
                onDismiss()
                item.action?.invoke()
            }
        }
    }
}

/** One level of an ink menu as drawn, in its floating frame; [onPick] gets a tapped line that can be picked. */
@Composable
fun InkMenuList(entries: List<InkMenuEntry>, modifier: Modifier = Modifier, maxItems: Int? = null, onPick: (InkMenuEntry.Item) -> Unit) {
    val hasChecks = entries.any { (it as? InkMenuEntry.Item)?.checked != null }
    val scroll = rememberScrollState()
    val lines = @Composable {
        entries.forEach { entry ->
            when (entry) {
                InkMenuEntry.Divider -> Box(Modifier.fillMaxWidth().height(InkMenuMetrics.dividerHeight), contentAlignment = Alignment.Center) {
                    Hairline(color = Ink.colors.shade)
                }
                is InkMenuEntry.Section -> Box(
                    Modifier.height(InkMenuMetrics.sectionHeight).padding(start = Metrics.spaceS + Metrics.spaceXs, end = Metrics.spaceL, bottom = Metrics.spaceXxs)
                        .semantics { heading() },
                    contentAlignment = Alignment.BottomStart,
                ) {
                    Text(entry.title, style = TextStyleToken.cell.style.copy(fontWeight = FontWeight.W600), color = Ink.colors.inkSoft, maxLines = 1)
                }
                is InkMenuEntry.Item -> MenuRow(entry, hasChecks) { onPick(entry) }
            }
        }
    }
    Column(modifier.widthIn(min = InkMenuMetrics.minWidth).width(IntrinsicSize.Max).floatingFrame()
        .padding(vertical = InkMenuMetrics.padding)) {
        if (maxItems != null && entries.size > maxItems) {
            Column(Modifier.heightIn(max = InkMenuMetrics.itemHeight * maxItems).verticalScroll(scroll)) { lines() }
        } else lines()
    }
}

@Composable
private fun MenuRow(item: InkMenuEntry.Item, hasChecks: Boolean, onTap: () -> Unit) {
    val c = Ink.colors
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val isCursor = pressed && item.isPickable
    val text = when {
        isCursor -> c.onInk
        !item.isEnabled -> c.inkFaint
        item.isDanger -> c.danger
        else -> c.ink
    }
    val soft = if (isCursor) c.onInk else if (!item.isEnabled) c.inkFaint else c.inkSoft
    Row(
        Modifier.fillMaxWidth().height(InkMenuMetrics.itemHeight)
            .background(if (isCursor) (if (item.isDanger) c.danger else c.selection) else Color.Transparent)
            .combinedClickable(source, null, enabled = item.isPickable, role = Role.Button, onClick = onTap)
            .semantics { if (item.checked == true) stateDescription = "선택됨" }
            .padding(start = Metrics.spaceS + Metrics.spaceXs, end = Metrics.spaceL),
        horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The column keeps its width on unticked lines, so every title starts at the same place.
        if (hasChecks) Box(Modifier.size(12.dp), contentAlignment = Alignment.Center) {
            if (item.checked == true) Glyph(GlyphKind.CHECK, text, size = 11.dp, weight = Metrics.lineBox)
        }
        item.swatch?.let { Mark(it.color, Modifier.alpha(if (item.isEnabled) 1f else 0.5f), size = 10.dp, shape = it.shape) }
        Text(item.title, style = TextStyleToken.body.style, color = text, maxLines = 1)
        Spacer(Modifier.weight(1f))
        item.detail?.let { Text(it, Modifier.padding(start = Metrics.spaceXxl), style = system(TextStyleToken.body.size, tabular = true), color = soft, maxLines = 1) }
        if (item.submenu != null) Text("›", Modifier.padding(start = Metrics.spaceXxl), style = chevron(11f), color = text)
    }
}

/**
 * A tap and a long press on the same view without a ripple (the iPad's long press stands in for the Mac's
 * right-click): open an [InkMenu] from [onLongPress]. [longPressLabel] names it for TalkBack.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.tapAndHold(onTap: () -> Unit, longPressLabel: String? = null, enabled: Boolean = true, onLongPress: () -> Unit): Modifier = composed {
    combinedClickable(remember { MutableInteractionSource() }, null, enabled = enabled, onLongClickLabel = longPressLabel,
        onLongClick = onLongPress, onClick = onTap)
}
