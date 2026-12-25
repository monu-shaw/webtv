package com.webtv.core

import java.net.URI

/** Explicit private IPv4 addresses keep this unauthenticated client on a home LAN. */
object ServerAddress {
    fun normalize(input: String): String {
        val text = input.trim().let { if ("://" in it) it else "http://$it" }
        val uri = try { URI(text) } catch (_: Exception) { throw IllegalArgumentException("Enter a LAN IP and port, for example 192.168.1.10:3000") }
        require(uri.scheme in listOf("http", "https") && uri.rawUserInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null && uri.path.orEmpty() in listOf("", "/")) {
            "Use only the server IP and port, without a path or login"
        }
        val host = uri.host.orEmpty()
        val octets = host.split('.').map { it.toIntOrNull() }
        require(octets.size == 4 && octets.all { it != null && it in 0..255 } &&
            host == octets.joinToString(".") &&
            (octets[0] == 10 || octets[0] == 192 && octets[1] == 168 ||
                octets[0] == 172 && octets[1]!! in 16..31)) { "Enter a private LAN IPv4 address (10.x, 172.16–31.x, or 192.168.x)" }
        require(uri.port == -1 || uri.port in 1..65535) { "Port must be between 1 and 65535" }
        return "${uri.scheme}://$host:${if (uri.port == -1) 3000 else uri.port}"
    }
}
