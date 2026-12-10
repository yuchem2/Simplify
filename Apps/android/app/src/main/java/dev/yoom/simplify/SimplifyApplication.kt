package dev.yoom.simplify

import android.app.Application
import dev.yoom.simplify.data.AppServices
import dev.yoom.simplify.phone.PhoneApp

/** Holds the app's stores and view state across activity restarts (turning, folding). */
class SimplifyApplication : Application() {
    val phone: PhoneApp by lazy { PhoneApp(AppServices(this)) }
}
