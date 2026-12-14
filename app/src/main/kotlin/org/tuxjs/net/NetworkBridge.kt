package org.tuxjs.net

import org.tuxjs.core.Json
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Enumeration des interfaces IPv4 locales, appelee depuis JNI sur le thread
 * du moteur JS. Permet a un script de detecter s'il est sur le meme reseau
 * qu'une cible (ex. derriere / devant une Freebox) avant un Wake-on-LAN.
 */
object NetworkBridge {

    fun interfacesJson(): String {
        val out = mutableListOf<Map<String, Any?>>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return "[]"
            for (iface in ifaces.asSequence()) {
                val up = try { iface.isUp } catch (_: Exception) { false }
                val loopback = try { iface.isLoopback } catch (_: Exception) { false }
                if (!up || loopback) continue
                for (addr in iface.interfaceAddresses) {
                    val ip = addr.address
                    if (ip !is Inet4Address || ip.isLoopbackAddress) continue
                    val prefix = addr.networkPrefixLength.toInt().coerceIn(0, 32)
                    val mask = maskFromPrefix(prefix)
                    val ipInt = ipv4ToInt(ip.address) ?: continue
                    val maskInt = ipv4ToInt(mask) ?: continue
                    val broadcast = intToIpv4(ipInt or maskInt.inv())
                    out.add(
                        linkedMapOf(
                            "address" to ip.hostAddress,
                            "netmask" to ipv4String(mask),
                            "broadcast" to broadcast,
                            "prefix" to prefix,
                        )
                    )
                }
            }
        } catch (_: Exception) {
            // Retourne ce qui a pu etre collecte.
        }
        return Json.write(out)
    }

    private fun maskFromPrefix(prefix: Int): ByteArray {
        val p = prefix.coerceIn(0, 32)
        val v = if (p == 0) 0 else (-1 shl (32 - p))
        return byteArrayOf(
            ((v ushr 24) and 0xff).toByte(),
            ((v ushr 16) and 0xff).toByte(),
            ((v ushr 8) and 0xff).toByte(),
            (v and 0xff).toByte(),
        )
    }

    private fun ipv4ToInt(bytes: ByteArray): Int? {
        if (bytes.size != 4) return null
        return ((bytes[0].toInt() and 0xff) shl 24) or
            ((bytes[1].toInt() and 0xff) shl 16) or
            ((bytes[2].toInt() and 0xff) shl 8) or
            (bytes[3].toInt() and 0xff)
    }

    private fun ipv4String(bytes: ByteArray): String {
        if (bytes.size != 4) return ""
        return "${bytes[0].toInt() and 0xff}.${bytes[1].toInt() and 0xff}.${bytes[2].toInt() and 0xff}.${bytes[3].toInt() and 0xff}"
    }

    private fun intToIpv4(v: Int): String {
        return "${(v ushr 24) and 0xff}.${(v ushr 16) and 0xff}.${(v ushr 8) and 0xff}.${v and 0xff}"
    }
}
