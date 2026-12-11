package dev.yoom.simplify.ui

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.yoom.simplify.R

val LocalTokens = staticCompositionLocalOf { LightTokens }

/** 설정 › 보기 › 무늬: calendar marks take their calendar's shape as well. */
val LocalShowsPatterns = compositionLocalOf { false }

/** What is brought into view (the caret being typed, a field taking the focus) is jumped to, as in a notes app, not slid to. */
@OptIn(ExperimentalFoundationApi::class)
private val JumpIntoView = object : BringIntoViewSpec {
    @Suppress("OVERRIDE_DEPRECATION")
    override val scrollAnimationSpec: AnimationSpec<Float> = snap()
}

/** The current theme's token colours: `Ink.colors.paper`. */
object Ink {
    val colors: TokenColors
        @Composable @ReadOnlyComposable get() = LocalTokens.current
}

val GowunBatang = FontFamily(
    Font(R.font.gowun_batang_regular, FontWeight.W400),
    Font(R.font.gowun_batang_bold, FontWeight.W700),
)

/** A token's text style; tabular styles get fixed-width digits. */
val TextStyleToken.style: TextStyle
    get() = TextStyle(
        fontFamily = if (display) GowunBatang else FontFamily.Default,
        fontSize = sizeSp, lineHeight = lineHeightSp, fontWeight = weight,
        fontFeatureSettings = if (tabular) "tnum" else null, lineBreak = Words, localeList = Korean,
    )

/** Korean wraps between words, as iOS does, not between any two syllables (`어디까지 바꿀지 골라 주 / 세요`). */
private val Words = LineBreak.Simple.copy(wordBreak = LineBreak.WordBreak.Phrase)

/** Phrase breaking follows the text's language, not the phone's: the app's words are Korean. */
private val Korean = LocaleList("ko-KR")

/** The display face at any size, as Swift's `Font.display`. Numbers in it are fixed-width. */
fun display(size: Float, bold: Boolean = true) = TextStyle(
    fontFamily = GowunBatang, fontSize = size.sp, fontWeight = if (bold) FontWeight.W700 else FontWeight.W400,
    fontFeatureSettings = "tnum", lineBreak = Words, localeList = Korean,
)

/**
 * Roboto draws › and + smaller than SF Pro at the same size; the phone's chevrons and plus signs are scaled
 * up by this so they read as large as on the iPhone (user's choice over drawing them).
 */
const val GLYPH_SCALE = 1.4f

/** A › in the system face, as large as the iPhone's at [size]. */
fun chevron(size: Float) = system(size * GLYPH_SCALE)

/** The system face at a size, as Swift's `.system(size:weight:)`. */
fun system(size: Float, weight: FontWeight = FontWeight.W400, tabular: Boolean = false) = TextStyle(
    fontSize = size.sp, fontWeight = weight, fontFeatureSettings = if (tabular) "tnum" else null, lineBreak = Words, localeList = Korean,
)

/**
 * The ink ledger over Material: token colours for light and dark, square corners everywhere, ink text.
 * Material parts (sheets, menus, dialogs) draw on paper with ink.
 */
@Composable
fun SimplifyTheme(showsPatterns: Boolean = false, content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val t = if (dark) DarkTokens else LightTokens
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = t.ink, onPrimary = t.onInk, secondary = t.ink, onSecondary = t.onInk,
        background = t.paper, onBackground = t.ink, surface = t.paper, onSurface = t.ink,
        surfaceVariant = t.raised, onSurfaceVariant = t.inkSoft, outline = t.ink, outlineVariant = t.shade,
        surfaceContainerLowest = t.paper, surfaceContainerLow = t.paper, surfaceContainer = t.paper,
        surfaceContainerHigh = t.paper, surfaceContainerHighest = t.paper, surfaceTint = t.paper,
        error = t.danger, scrim = androidx.compose.ui.graphics.Color.Black.copy(alpha = Metrics.opacityScrim),
    )
    val none = RoundedCornerShape(0.dp)
    val square = Shapes(none, none, none, none, none)
    MaterialTheme(colorScheme = scheme, shapes = square) {
        CompositionLocalProvider(
            LocalTokens provides t,
            LocalShowsPatterns provides showsPatterns,
            LocalContentColor provides t.ink,
            LocalTextStyle provides TextStyleToken.item.style,
            LocalBringIntoViewSpec provides JumpIntoView,
            content = content,
        )
    }
}
