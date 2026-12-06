package com.example.bank

import android.content.Context
import android.net.ConnectivityManager
import java.net.Inet6Address

/**
 * Headers that tell the bank the user is present (the daily limit of background requests doesn't apply then).
 * Only send them for requests while the app is open.
 */
object PsuHeaders {
    private const val USER_AGENT = "Psu-User-Agent"
    private const val IP_ADDRESS = "Psu-Ip-Address"

    fun build(context: Context, required: List<String>): Map<String, String> {
        val available = buildMap {
            put(USER_AGENT, EnableBankingClient.USER_AGENT)
            put("Psu-Accept", "application/json")
            put("Psu-Accept-Charset", "utf-8")
            put("Psu-Accept-Encoding", "identity")
            put("Psu-Accept-Language", "de")
            publicIpv6(context)?.let { put(IP_ADDRESS, it) }
        }
        return select(required, available)
    }

    /** All required headers or none: the API rejects an incomplete set. */
    internal fun select(required: List<String>, available: Map<String, String>): Map<String, String> {
        val needed = required.map { name -> available.keys.firstOrNull { it.equals(name, ignoreCase = true) } ?: return emptyMap() }
        return (needed + USER_AGENT + IP_ADDRESS).distinct()
            .mapNotNull { name -> available[name]?.let { name to it } }
            .toMap()
    }

    /**
     * Public address of this phone. IPv4 addresses are hidden behind the router; asking a third party for it isn't
     * worth it – without the address the request simply counts as a background request.
     */
    private fun publicIpv6(context: Context): String? = runCatching {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        manager.getLinkProperties(manager.activeNetwork)?.linkAddresses.orEmpty()
            .map { it.address }
            .filterIsInstance<Inet6Address>()
            .firstOrNull { it.address[0].toInt() and 0xE0 == 0x20 } // 2000::/3 = globally routable
            ?.hostAddress?.substringBefore('%')
    }.getOrNull()
}
