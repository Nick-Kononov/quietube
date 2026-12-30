package dev.quietube.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** How long optional anonymous requests stay quiet after YouTube answers 429 or asks for a bot check. */
internal const val RATE_LIMIT_PAUSE_MS = 10 * 60 * 1000L

/** Shared by everything the app requests on its own: one refusal quiets them all. Never blocks what the user asks for. */
@Singleton
class RateLimitPause internal constructor(private val clock: () -> Long) {
    @Inject constructor() : this(SystemClock::elapsedRealtime)
    @Volatile private var until = Long.MIN_VALUE
    val active: Boolean get() = clock() < until
    fun trip() { until = clock() + RATE_LIMIT_PAUSE_MS }
}

@Singleton
class NetworkStatus @Inject constructor(@ApplicationContext private val context: Context) {
    /** Wi-Fi that isn't metered: a phone hotspot is Wi-Fi but spends the user's mobile data. */
    fun onUnmeteredWifi(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
}
