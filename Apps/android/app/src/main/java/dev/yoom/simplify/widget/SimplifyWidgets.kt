package dev.yoom.simplify.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Box
import androidx.glance.layout.fillMaxSize
import dev.yoom.simplify.SimplifyApplication
import dev.yoom.simplify.core.calendar.EventWriter
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.store.parseUuid
import dev.yoom.simplify.core.widget.SharedSettings
import dev.yoom.simplify.core.widget.WidgetContent
import dev.yoom.simplify.core.widget.WidgetData
import dev.yoom.simplify.core.widget.WidgetStore
import dev.yoom.simplify.core.widget.sample
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant

/**
 * The home-screen widgets (docs/MOBILE_SCREENS.md §4; Swift's `PhoneWidgets`). They read the app's own stores
 * in the app's process ([SimplifyApplication.services]) and never reach the network.
 */
object SimplifyWidgets {
    private const val TAG = "SimplifyWidgets"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Moves on every [refresh]: widgets already on screen read the stores again. */
    internal val revision = MutableStateFlow(0)

    private val widgets: List<GlanceAppWidget> get() =
        listOf(NextEventWidget(), TodayTodoWidget(), TodayWidget(), TodayMemoWidget(), MonthWidget(), MonthCalendarWidget())

    /** Draws every widget again from the stores; call it whenever their data, the settings or the clock changed. */
    fun refresh(context: Context) {
        scope.launch { refreshNow(context) }
    }

    /** [refresh], done when every widget has been handed its update (a receiver's process may end right after). */
    suspend fun refreshNow(context: Context) {
        val app = context.applicationContext
        revision.value++
        widgets.forEach { runCatching { it.updateAll(app) }.onFailure { e -> Log.w(TAG, "update failed", e) } }
    }

    /** What every widget reads at one moment; also sets the alarm for the next moment the content changes by itself. */
    internal suspend fun load(context: Context): WidgetMoment = withContext(Dispatchers.IO) {
        val services = (context.applicationContext as SimplifyApplication).services
        val calendar = SimplifyCalendar(SharedSettings.firstWeekday(services.defaults))
        val now = Instant.now()
        val pending = EventWriter.storedWrites(File(services.files, "PendingWrites.json"))
        val data = WidgetStore.load(now, calendar, services.cache, services.diary, pending, services.defaults)
        schedule(context, WidgetContent.nextChange(now, data.events, calendar))
        WidgetMoment(data, now, calendar)
    }

    /** One inexact alarm (no exact-alarm permission); a new one replaces the last. */
    private fun schedule(context: Context, at: Instant) {
        val app = context.applicationContext
        val intent = PendingIntent.getBroadcast(app, 0, Intent(app, WidgetClock::class.java).setAction(WidgetClock.TICK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        app.getSystemService(AlarmManager::class.java).set(AlarmManager.RTC, at.toEpochMilli(), intent)
    }

    /** The widget picker's pictures, drawn from the sample (Android 15+); once per install or update, as they are rate limited. */
    fun publishPreviews(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        val app = context.applicationContext
        val installed = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime
        val prefs = app.getSharedPreferences("widgets", Context.MODE_PRIVATE)
        if (prefs.getLong("previewsFor", 0) == installed) return
        scope.launch {
            val manager = GlanceAppWidgetManager(app)
            val receivers = listOf(NextEventReceiver::class, TodayTodoReceiver::class, TodayReceiver::class, TodayMemoReceiver::class,
                MonthReceiver::class, MonthCalendarReceiver::class)
            val ok = receivers.all { runCatching { manager.setWidgetPreviews(it) }.getOrNull() == GlanceAppWidgetManager.SET_WIDGET_PREVIEWS_RESULT_SUCCESS }
            if (ok) prefs.edit().putLong("previewsFor", installed).apply()
        }
    }
}

/** The data and the moment one widget draws (Swift's `WidgetMoment`). */
class WidgetMoment(val data: WidgetData, val now: Instant, val calendar: SimplifyCalendar) {
    val today = WidgetContent.day(now, data.events, calendar)
}

/** Every widget: the surface, sized exactly, reading the stores again on [SimplifyWidgets.refresh]. */
abstract class SimplifyWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    @Composable
    abstract fun Content(moment: WidgetMoment)

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        // Read before the load: a refresh landing during it then still reloads.
        val firstRevision = SimplifyWidgets.revision.value
        val first = SimplifyWidgets.load(context)
        provideContent {
            val revision by SimplifyWidgets.revision.collectAsState()
            // A running session is only recomposed by `update`; the revision makes it read the stores again.
            val moment by produceState(first, revision) { if (revision != firstRevision) value = SimplifyWidgets.load(context) }
            Surface { Content(moment) }
        }
    }

    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        val calendar = SimplifyCalendar()
        val now = Instant.now()
        provideContent { Surface { Content(WidgetMoment(WidgetData.sample(now, calendar), now, calendar)) } }
    }

    @Composable
    private fun Surface(content: @Composable () -> Unit) {
        Box(GlanceModifier.fillMaxSize().background(WidgetInk.surface).cornerRadius(dev.yoom.simplify.ui.Metrics.radiusWidget)) { content() }
    }
}

class NextEventReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = NextEventWidget() }
class TodayTodoReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = TodayTodoWidget() }
class TodayReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = TodayWidget() }
class TodayMemoReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = TodayMemoWidget() }
class MonthReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = MonthWidget() }
class MonthCalendarReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = MonthCalendarWidget() }

/** The widgets' own alarm (an event starts or ends, midnight) and the clock or time zone set anew. */
class WidgetClock : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // A process woken by the alarm alone may be ended once this returns; the next alarm is set in the load.
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try { SimplifyWidgets.refreshNow(context) } finally { pending.finish() }
        }
    }

    companion object {
        const val TICK = "dev.yoom.simplify.widget.TICK"
    }
}

/** A ToDo's box in a widget: ticks or unticks it in the store, then the app (if it runs) and the widgets read again. */
class ToggleTodo : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[ID]?.let(::parseUuid) ?: return
        val done = parameters[DONE] ?: return
        val app = context.applicationContext as SimplifyApplication
        // A running app writes it in turn with its own ToDo changes (and sends it with them); otherwise straight to the store.
        val phone = app.phoneIfRunning
        if (phone != null) withContext(Dispatchers.Main) { phone.todos.setDone(id, done) }.join()
        else withContext(Dispatchers.IO) { WidgetStore.setTodo(id, done, app.services.diary, app.services.defaults) }
        SimplifyWidgets.refreshNow(context)
    }

    companion object {
        val ID = ActionParameters.Key<String>("todo")
        val DONE = ActionParameters.Key<Boolean>("done")
    }
}
