package app.talaria

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest

/**
 * #203: the phone's news of its networks, from Android, never asked for. The app's default network alone isn't enough: while a VPN
 * is it, Wi-Fi or mobile data going and coming under it isn't news of it, and a VPN that isn't it comes and goes unheard. So the
 * real networks and the VPNs are listened to as well, with or without internet of their own. One change can be told two or three
 * times; whoever listens joins them.
 *
 * [news], on Android's thread; its argument: a stream that is open may be over a way that is gone (another default network, a VPN
 * that came, or the first real network after there was none). One more real network, or one of several gone, isn't that: a VPN
 * moves over to another by itself, with what is open through it.
 *
 * Three listeners for as long as the app's process lives (Android allows 100); [stop] ends them.
 */
internal class Networks(private val cm: ConnectivityManager, private val news: (lines: Boolean) -> Unit) {
    /** The one Android gives this app. */
    val inUse = object : ConnectivityManager.NetworkCallback() {
        private var first = runCatching { cm.activeNetwork }.getOrNull() != null // the one in use is announced at once; started offline, the first is news
        override fun onAvailable(network: Network) { if (first) first = false else news(true) }
        override fun onLost(network: Network) = news(false)
    }

    /** All of a kind. Each there already is named as the listening starts: no news. */
    inner class Kind(there: List<Network>, private val vpn: Boolean) : ConnectivityManager.NetworkCallback() {
        private val here = HashSet(there)
        override fun onAvailable(network: Network) { val none = here.isEmpty(); if (here.add(network)) news(vpn || none) }
        override fun onLost(network: Network) { here.remove(network); news(false) }
    }
    val real: Kind
    val vpns: Kind

    init {
        @Suppress("DEPRECATION") // only to know which are there before the listening starts
        val there = runCatching { (cm.allNetworks.toList() + listOfNotNull(cm.activeNetwork)).distinct() }.getOrDefault(emptyList())
        val (v, r) = there.partition { n -> runCatching { cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }.getOrNull() == true }
        real = Kind(r, vpn = false); vpns = Kind(v, vpn = true)
        // Android refuses when an app has too many: then what the others say has to do.
        runCatching { cm.registerDefaultNetworkCallback(inUse) }
        runCatching { cm.registerNetworkCallback(realOnes(), real) }
        runCatching { cm.registerNetworkCallback(vpnsOnly(), vpns) }
    }

    fun stop() { for (c in listOf(inUse, real, vpns)) runCatching { cm.unregisterNetworkCallback(c) } }

    companion object {
        /** Asks for no internet: a home network without it can hold an agent. A request leaves VPNs out by itself. */
        fun realOnes(): NetworkRequest = NetworkRequest.Builder().build()
        /** Nor here: Tailscale carries only its own addresses. */
        fun vpnsOnly(): NetworkRequest = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_VPN).removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
    }
}
