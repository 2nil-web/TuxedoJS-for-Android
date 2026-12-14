package org.tuxjs.net

import org.tuxjs.core.Json
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Wake-on-LAN en UDP, appele depuis JNI sur le thread du moteur JS.
 *
 * `optionsJson` accepte `host` (ou `broadcast`) et `port` (defaut 9).
 * Le resultat est un objet JSON : `{ok, bytes, mac, target}` en cas de succes,
 * `{error}` sinon (le pont JNI le transforme en `WolError`).
 */
object WolBridge {

    fun send(mac: String, optionsJson: String): String {
        return try {
            val opts = try { Json.parse(optionsJson) } catch (_: Exception) { null } as? Map<*, *>
            val host = (opts?.get("host") as? String)
                ?: (opts?.get("broadcast") as? String)
                ?: "255.255.255.255"
            val port = (opts?.get("port") as? Number)?.toInt() ?: 9
            if (port !in 1..65535) throw IllegalArgumentException("Port UDP invalide")

            val hex = normalizeMac(mac)
                ?: throw IllegalArgumentException("Adresse MAC invalide (attendu AA:BB:CC:DD:EE:FF)")

            val packet = buildMagicPacket(hex)
            val address = InetAddress.getByName(host)
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.send(DatagramPacket(packet, packet.size, address, port))
            }
            Json.write(
                linkedMapOf(
                    "ok" to true,
                    "bytes" to packet.size,
                    "mac" to hex,
                    "target" to host,
                )
            )
        } catch (e: Exception) {
            Json.write(mapOf("error" to (e.message ?: "Wake-on-LAN failed")))
        }
    }

    private fun normalizeMac(input: String): String? {
        val sb = StringBuilder(12)
        for (c in input) {
            when (c) {
                ':', '-', '.', ' ', '\t' -> continue
                else -> {
                    val lower = c.lowercaseChar()
                    if (c !in '0'..'9' && lower !in 'a'..'f') return null
                    sb.append(c.uppercaseChar())
                }
            }
        }
        return if (sb.length == 12) sb.toString() else null
    }

    private fun buildMagicPacket(hex: String): ByteArray {
        val packet = ByteArray(6 + 16 * 6)
        for (i in 0 until 6) packet[i] = 0xFF.toByte()
        val macBytes = ByteArray(6) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        for (repeat in 0 until 16) {
            System.arraycopy(macBytes, 0, packet, 6 + repeat * 6, 6)
        }
        return packet
    }
}
