package dev.quietube.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** How long optional anonymous lookups stay quiet after YouTube answers 429. */
internal const val RATE_LIMIT_PAUSE_MS = 10 * 60 * 1000L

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
