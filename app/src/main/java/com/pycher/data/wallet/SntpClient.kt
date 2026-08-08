package com.pycher.data.wallet

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicReference

/**
 * Tiny SNTP (NTP over UDP) client — a UTC anchor used ONLY to sanity-check the device wall clock and bound the
 * snipe clock-sync confidence (the fire itself is driven by chain time, not this). Stores the offset against the
 * MONOTONIC clock so a subsequent wall-clock step doesn't invalidate it: utcNow ≈ elapsedRealtime() + offset.
 */
class SntpClient(private val host: String = "time.google.com") {

    private val offset = AtomicReference<Long?>(null) // (ntpUtcMs - elapsedRealtimeMs) at sync

    /** The device's wall-clock error vs UTC (ms), or null if never synced. */
    fun offsetMs(): Long? = offset.get()

    /** Query [host] once (best-effort; failures are swallowed). Safe to call periodically. */
    suspend fun refresh(): Unit = withContext(Dispatchers.IO) {
        runCatching {
            DatagramSocket().use { socket ->
                socket.soTimeout = 3000
                val addr = InetAddress.getByName(host)
                val buf = ByteArray(48)
                buf[0] = 0b00_100_011 // LI=0, VN=4, Mode=3 (client)
                val t0Elapsed = SystemClock.elapsedRealtime()
                socket.send(DatagramPacket(buf, buf.size, addr, 123))
                val resp = DatagramPacket(buf, buf.size)
                socket.receive(resp)
                val t3Elapsed = SystemClock.elapsedRealtime()
                // Transmit Timestamp (bytes 40..47, seconds since 1900) ≈ the server clock at the exchange midpoint,
                // so anchor it directly to the monotonic midpoint: offset = serverUtc − midElapsed.
                val serverUtcMs = ntpToUnixMs(buf, 40)
                val midElapsed = (t0Elapsed + t3Elapsed) / 2
                offset.set(serverUtcMs - midElapsed)
            }
        }
        Unit
    }

    private fun ntpToUnixMs(buf: ByteArray, offset: Int): Long {
        var seconds = 0L
        for (i in 0 until 4) seconds = (seconds shl 8) or (buf[offset + i].toLong() and 0xff)
        var fraction = 0L
        for (i in 4 until 8) fraction = (fraction shl 8) or (buf[offset + i].toLong() and 0xff)
        val millis = (fraction * 1000L) shr 32
        return (seconds - NTP_UNIX_EPOCH_DIFF) * 1000L + millis
    }

    private companion object {
        const val NTP_UNIX_EPOCH_DIFF = 2_208_988_800L // seconds between 1900-01-01 and 1970-01-01
    }
}
