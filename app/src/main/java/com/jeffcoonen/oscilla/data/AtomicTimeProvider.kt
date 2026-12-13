package com.jeffcoonen.oscilla.data

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.max

private const val TAG = "AtomicTimeProvider"
private const val NTP_PORT = 123
private const val NTP_PACKET_SIZE = 48
private const val NTP_MODE_CLIENT = 3
private const val NTP_VERSION = 3
private const val TRANSMIT_TIME_OFFSET = 40
private const val RECEIVE_TIME_OFFSET = 32
private const val OFFSET_1900_TO_1970 = 2208988800L // Seconds between 1900-01-01 and 1970-01-01

data class AtomicSyncSnapshot(
    val synced: Boolean,
    val source: String,
    val rttMs: Long,
    val deviceClockOffsetMs: Long,
    val anchorAtomicEpochMs: Long,
    val anchorElapsedRealtimeMs: Long
) {
    /**
     * Converts any SystemClock.elapsedRealtime() monotonic timestamp to exact Atomic UTC epoch ms.
     */
    fun toAtomicEpochMs(elapsedRealtimeMs: Long = SystemClock.elapsedRealtime()): Long {
        return anchorAtomicEpochMs + (elapsedRealtimeMs - anchorElapsedRealtimeMs)
    }

    companion object {
        fun unsyncedDeviceFallback(): AtomicSyncSnapshot {
            val now = System.currentTimeMillis()
            val elapsed = SystemClock.elapsedRealtime()
            return AtomicSyncSnapshot(
                synced = false,
                source = "Device Clock (Unsynced)",
                rttMs = 0L,
                deviceClockOffsetMs = 0L,
                anchorAtomicEpochMs = now,
                anchorElapsedRealtimeMs = elapsed
            )
        }
    }
}

class AtomicTimeProvider {
    private val ntpHosts = listOf(
        "time.google.com",
        "time.cloudflare.com",
        "time.nist.gov",
        "pool.ntp.org"
    )

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    suspend fun syncAtomicTime(): AtomicSyncSnapshot = withContext(Dispatchers.IO) {
        // 1. Try SNTP (UDP port 123) across primary atomic pools; take 3 samples & keep lowest RTT
        for (host in ntpHosts) {
            try {
                var bestSample: AtomicSyncSnapshot? = null
                repeat(3) {
                    val sample = querySntpServer(host, timeoutMs = 2200)
                    if (sample != null && (bestSample == null || sample.rttMs < bestSample.rttMs)) {
                        bestSample = sample
                    }
                }
                if (bestSample != null) {
                    Log.d(TAG, "SNTP synced via ${bestSample.source}, RTT=${bestSample.rttMs}ms, offset=${bestSample.deviceClockOffsetMs}ms")
                    return@withContext bestSample
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "SNTP query failed for $host: ${e.message}")
            }
        }

        // 2. Fallback: HTTPS time endpoint (in case UDP port 123 is blocked by local firewall)
        val httpsSample = queryHttpsFallback()
        if (httpsSample != null) {
            Log.d(TAG, "HTTPS time synced via ${httpsSample.source}, RTT=${httpsSample.rttMs}ms")
            return@withContext httpsSample
        }

        Log.w(TAG, "All network time servers unreachable; falling back to device clock.")
        AtomicSyncSnapshot.unsyncedDeviceFallback()
    }

    private fun querySntpServer(host: String, timeoutMs: Int): AtomicSyncSnapshot? {
        val address = InetAddress.getByName(host)
        val buffer = ByteArray(NTP_PACKET_SIZE)
        buffer[0] = ((NTP_VERSION shl 3) or NTP_MODE_CLIENT).toByte()

        DatagramSocket().use { socket ->
            socket.soTimeout = timeoutMs
            val requestPacket = DatagramPacket(buffer, buffer.size, address, NTP_PORT)

            val t1Wall = System.currentTimeMillis()
            val t1Elapsed = SystemClock.elapsedRealtime()
            writeTimeStamp(buffer, TRANSMIT_TIME_OFFSET, t1Wall)

            socket.send(requestPacket)

            val responsePacket = DatagramPacket(buffer, buffer.size)
            socket.receive(responsePacket)

            val t4Elapsed = SystemClock.elapsedRealtime()
            val roundTripElapsed = max(0L, t4Elapsed - t1Elapsed)
            val t4Wall = t1Wall + roundTripElapsed

            val t2Receive = readTimeStamp(buffer, RECEIVE_TIME_OFFSET)
            val t3Transmit = readTimeStamp(buffer, TRANSMIT_TIME_OFFSET)
            if (t2Receive <= 0L || t3Transmit <= 0L) return null

            val serverProcessing = max(0L, t3Transmit - t2Receive)
            val rtt = max(1L, roundTripElapsed - serverProcessing)
            // RFC 4330 clock offset: ((t2 - t1) + (t3 - t4)) / 2
            val clockOffset = ((t2Receive - t1Wall) + (t3Transmit - t4Wall)) / 2L
            val atomicAtT4 = t4Wall + clockOffset

            return AtomicSyncSnapshot(
                synced = true,
                source = host,
                rttMs = rtt,
                deviceClockOffsetMs = clockOffset,
                anchorAtomicEpochMs = atomicAtT4,
                anchorElapsedRealtimeMs = t4Elapsed
            )
        }
    }

    private fun queryHttpsFallback(): AtomicSyncSnapshot? {
        val urls = listOf(
            "https://clients3.google.com/generate_204",
            "https://www.cloudflare.com/cdn-cgi/trace"
        )
        val rfc1123 = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
        }
        for (url in urls) {
            try {
                val request = Request.Builder().url(url).head().build()
                val t1Elapsed = SystemClock.elapsedRealtime()
                httpClient.newCall(request).execute().use { response ->
                    val t4Elapsed = SystemClock.elapsedRealtime()
                    val dateHeader = response.header("Date") ?: return@use
                    val parsedDate = rfc1123.parse(dateHeader) ?: return@use
                    val rtt = max(1L, t4Elapsed - t1Elapsed)
                    // HTTP Date header has 1-second resolution; add +500ms midpoint + half RTT
                    val estimatedAtomic = parsedDate.time + 500L + (rtt / 2L)
                    val offset = estimatedAtomic - System.currentTimeMillis()
                    return AtomicSyncSnapshot(
                        synced = true,
                        source = "HTTPS (${request.url.host})",
                        rttMs = rtt,
                        deviceClockOffsetMs = offset,
                        anchorAtomicEpochMs = estimatedAtomic,
                        anchorElapsedRealtimeMs = t4Elapsed
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "HTTPS time fallback failed for $url: ${e.message}")
            }
        }
        return null
    }

    private fun writeTimeStamp(buffer: ByteArray, offset: Int, timeMs: Long) {
        val seconds = (timeMs / 1000L) + OFFSET_1900_TO_1970
        val milliseconds = timeMs % 1000L
        val fraction = (milliseconds * 0x100000000L) / 1000L

        buffer[offset] = (seconds shr 24).toByte()
        buffer[offset + 1] = (seconds shr 16).toByte()
        buffer[offset + 2] = (seconds shr 8).toByte()
        buffer[offset + 3] = seconds.toByte()
        buffer[offset + 4] = (fraction shr 24).toByte()
        buffer[offset + 5] = (fraction shr 16).toByte()
        buffer[offset + 6] = (fraction shr 8).toByte()
        buffer[offset + 7] = fraction.toByte()
    }

    private fun readTimeStamp(buffer: ByteArray, offset: Int): Long {
        val seconds = readUnsigned32(buffer, offset)
        val fraction = readUnsigned32(buffer, offset + 4)
        if (seconds == 0L && fraction == 0L) return 0L
        return ((seconds - OFFSET_1900_TO_1970) * 1000L) + ((fraction * 1000L) / 0x100000000L)
    }

    private fun readUnsigned32(buffer: ByteArray, offset: Int): Long {
        val b0 = buffer[offset].toLong() and 0xFF
        val b1 = buffer[offset + 1].toLong() and 0xFF
        val b2 = buffer[offset + 2].toLong() and 0xFF
        val b3 = buffer[offset + 3].toLong() and 0xFF
        return (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
    }
}
