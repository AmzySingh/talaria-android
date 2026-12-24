package app.talaria

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** What the phone itself knows about Tailscale: read once, when an error or the home status is built, or an agent didn't answer. Never polled. */
object Tailscale {
    const val PACKAGE = "com.tailscale.ipn"

    /**
     * Only when there is a network and none of them is a VPN, so Tailscale can't be on. Any other VPN, no network at all,
     * or anything the phone doesn't tell: false, and the usual words stay.
     */
    fun off(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        if (cm.activeNetwork == null) return false
        @Suppress("DEPRECATION") val all = cm.allNetworks
        all.isNotEmpty() && all.all { n -> cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == false }
    }.getOrDefault(false)

    /** #203: an agent at this address is reached through Tailscale: a name or a number only Tailscale gives out. One on the home network isn't. */
    fun carries(baseUrl: String): Boolean {
        val host = baseUrl.toHttpUrlOrNull()?.host ?: return false
        val v4 = host.split('.').map { it.toIntOrNull() }
        return host.endsWith(".ts.net") || host.startsWith("fd7a:115c:a1e0:") || (v4.size == 4 && null !in v4 && v4[0] == 100 && v4[1] in 64..127)
    }

    /** Opens Tailscale, or its store page if it isn't installed. False: the phone can do neither. */
    fun open(ctx: Context): Boolean = listOfNotNull(
        ctx.packageManager.getLaunchIntentForPackage(PACKAGE),
        Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$PACKAGE")),
        Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$PACKAGE")),
    ).any { runCatching { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }

    /** For a toast or a button. */
    fun openOr(ctx: Context, toaster: app.talaria.chat.Messages) { if (!open(ctx)) toaster.show("This phone couldn't open Tailscale.") }

    const val OPEN = "Open Tailscale"
    fun words(agent: String) = "Tailscale is off, so $agent can't be reached."
}
