package dev.yoom.simplify

import android.app.Application
import dev.yoom.simplify.data.AppServices
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.phone.PhoneSample

/** Holds the app's stores and view state across activity restarts (turning, folding). */
class SimplifyApplication : Application() {
    /** Set before [phone] is first read: debug screenshots (PhoneSample), in memory only. */
    var sampleShot: String? = null
    private val phoneLazy = lazy { sampleShot?.let { PhoneSample.app(this, it) } ?: PhoneApp(services) }
    val phone: PhoneApp by phoneLazy

    /** The running app, or null: the widgets tell it about their changes but never start it (it syncs). */
    val phoneIfRunning: PhoneApp? get() = if (phoneLazy.isInitialized()) phone else null

    /** The stores alone, which the widgets read: the app's own once it runs, so both share one Room; no controllers, no network. */
    val services: AppServices by lazy { phoneIfRunning?.services ?: AppServices(this) }
}
