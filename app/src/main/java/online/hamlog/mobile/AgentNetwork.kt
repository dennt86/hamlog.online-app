package online.hamlog.mobile

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.LinkProperties
import java.net.Inet4Address
import java.net.InetAddress

data class WifiRoute(val network: Network, val address: Inet4Address, val prefixLength: Int)

object AgentNetwork {
    fun wifiRoute(context: Context): WifiRoute? = runCatching {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        manager.allNetworks.asSequence().mapNotNull { network ->
            val capabilities = manager.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return@mapNotNull null
            val links: LinkProperties = manager.getLinkProperties(network) ?: return@mapNotNull null
            val link = links.linkAddresses.firstOrNull { it.address is Inet4Address } ?: return@mapNotNull null
            WifiRoute(network, link.address as Inet4Address, link.prefixLength)
        }.firstOrNull()
    }.getOrNull()

    fun parseIpv4(value: String): Inet4Address? {
        val parts = value.trim().split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for (i in parts.indices) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || part.any { !it.isDigit() }) return null
            val octet = part.toIntOrNull()?.takeIf { it in 0..255 } ?: return null
            bytes[i] = octet.toByte()
        }
        return runCatching { InetAddress.getByAddress(bytes) as Inet4Address }.getOrNull()
    }

    fun isInSubnet(candidate: InetAddress, route: WifiRoute): Boolean {
        val address = candidate as? Inet4Address ?: return false
        val prefix = route.prefixLength.coerceIn(0, 32)
        val a = address.address
        val b = route.address.address
        val wholeBytes = prefix / 8
        for (i in 0 until wholeBytes) if (a[i] != b[i]) return false
        val remainingBits = prefix % 8
        if (remainingBits == 0) return true
        val mask = (0xff shl (8 - remainingBits)) and 0xff
        return (a[wholeBytes].toInt() and 0xff and mask) == (b[wholeBytes].toInt() and 0xff and mask)
    }

    fun isUsableHost(candidate: InetAddress, route: WifiRoute): Boolean {
        if (!isInSubnet(candidate, route) || candidate == route.address) return false
        val hostBits = 32 - route.prefixLength.coerceIn(0, 32)
        if (hostBits <= 1) return true
        val bytes = (candidate as Inet4Address).address
        val addressValue = bytes.fold(0L) { value, byte -> (value shl 8) or (byte.toLong() and 0xff) }
        val hostMask = (1L shl hostBits) - 1L
        val hostPart = addressValue and hostMask
        return hostPart != 0L && hostPart != hostMask
    }
}
