package dev.yoom.simplify

import android.app.Application
import dev.yoom.simplify.data.AppServices
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.phone.PhoneSample

/** Holds the app's stores and view state across activity restarts (turning, folding). */
class SimplifyApplication : Application() {
    /** Set before [phone] is first read: debug screenshots (PhoneSample), in memory only. */
    var sampleShot: String? = null
    val phone: PhoneApp by lazy {
        sampleShot?.let { PhoneSample.app(this, it) } ?: PhoneApp(AppServices(this))
    }
}
