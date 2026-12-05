package com.xdisplay

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import kotlin.math.roundToInt

/**
 * Probes Android MediaCodec hardware capabilities and normalizes OEM-specific display values
 * (fractional refresh rates, portrait-first panels, and software-only HEVC decoders).
 */
object DeviceCapabilities {
    data class Capabilities(
        val supportsHardwareHevc: Boolean,
        val maxDecodingPixelRate: Int
    )

    private val STANDARD_REFRESH_RATES = intArrayOf(60, 90, 120, 144)
    private const val DEFAULT_PIXEL_RATE = 250_000_000
    private const val MIN_PIXEL_RATE = 124_416_000 // 1920x1080 @ 60 Hz
    private const val MAX_PIXEL_RATE = 1_500_000_000

    /**
     * Returns true if [name] identifies a software/CPU decoder (Google/AOSP C2/OMX, FFmpeg, or
     * vendor software fallback) rather than dedicated SoC hardware silicon.
     */
    fun isSoftwareCodecName(name: String): Boolean {
        val lower = name.lowercase()
        if (lower.startsWith("omx.google.") || lower.startsWith("c2.android.")) return true
        if (lower.startsWith("omx.ffmpeg.") || lower.startsWith("c2.ffmpeg.")) return true
        if (lower.startsWith("omx.sw.") || lower.startsWith("c2.sw.")) return true
        if (lower.contains(".sw.") || lower.contains(".software.")) return true
        if ((lower.startsWith("omx.sec.") || lower.startsWith("c2.sec.")) && lower.contains(".sw")) return true
        if ((lower.startsWith("omx.mtk.") || lower.startsWith("c2.mtk.")) && lower.contains(".sw")) return true
        return false
    }

    /**
     * Snaps OEM fractional refresh rates (e.g. `59.94`, `89.99`, `119.88`, `143.99`, `165`)
     * to the nearest standard Windows virtual display refresh rate in `{60, 90, 120, 144}`.
     */
    fun snapRefreshRate(rawHz: Float): Int {
        if (!rawHz.isFinite() || rawHz <= 0f) return 60
        val rounded = rawHz.roundToInt().coerceIn(60, 144)
        for (std in STANDARD_REFRESH_RATES) {
            if (kotlin.math.abs(rounded - std) <= 2) return std
        }
        return rounded
    }

    /** Ensures landscape `(width, height)` with a safe minimum floor. */
    fun normalizeLandscapeSize(width: Int, height: Int): Pair<Int, Int> {
        val w = maxOf(width, height).coerceAtLeast(320)
        val h = minOf(width, height).coerceAtLeast(240)
        return Pair(w, h)
    }

    /** Validates a strict dotted-quad IPv4 address with optional `:port` already stripped. */
    fun isValidIpv4Address(host: String): Boolean {
        if (host.isEmpty() || host.any { it.isWhitespace() }) return false
        val octets = host.split('.')
        if (octets.size != 4) return false
        return octets.all { part ->
            if (part.isEmpty() || part.length > 3) return false
            if (part.length > 1 && part.startsWith('0')) return false
            if (!part.all { it in '0'..'9' }) return false
            val v = part.toIntOrNull() ?: return false
            v in 0..255
        }
    }

    private fun isHardwareAcceleratedCodec(info: MediaCodecInfo): Boolean {
        if (isSoftwareCodecName(info.name)) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated
        } else {
            true
        }
    }

    private fun maxPixelRateFor(caps: MediaCodecInfo.VideoCapabilities): Long {
        val maxW = caps.supportedWidths.upper
        val maxH = caps.supportedHeights.upper
        val frameRates = runCatching { caps.getSupportedFrameRatesFor(1920, 1080) }.getOrNull()
        val hdRate = frameRates?.upper ?: 60.0
        val hdEstimate = (1920.0 * 1080.0 * hdRate).toLong()
        val panelRate = runCatching { caps.getSupportedFrameRatesFor(maxW.coerceAtMost(3840), maxH.coerceAtMost(2160)) }.getOrNull()
        val hiEstimate = if (panelRate != null) {
            (maxW.coerceAtMost(3840).toDouble() * maxH.coerceAtMost(2160).toDouble() * panelRate.upper).toLong()
        } else {
            0L
        }
        return maxOf(hdEstimate, hiEstimate)
    }

    /**
     * Queries Android's codec registry safely. Never throws even on customized OEM ROMs.
     */
    fun probe(panelWidth: Int, panelHeight: Int, panelFps: Int): Capabilities {
        val (w, h) = normalizeLandscapeSize(panelWidth, panelHeight)
        val fps = panelFps.coerceIn(30, 144).toDouble()
        return runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            var hwHevc = false
            var bestPixelRate = 0L

            for (info in list) {
                if (info.isEncoder) continue
                if (!isHardwareAcceleratedCodec(info)) continue
                for (type in info.supportedTypes) {
                    val mime = type.lowercase()
                    if (mime != "video/hevc" && mime != "video/avc") continue
                    val vcaps = runCatching { info.getCapabilitiesForType(type).videoCapabilities }.getOrNull()
                        ?: continue
                    bestPixelRate = maxOf(bestPixelRate, maxPixelRateFor(vcaps))
                    if (mime == "video/hevc") {
                        val supportsPanel = runCatching {
                            vcaps.areSizeAndRateSupported(w, h, fps) ||
                                vcaps.isSizeSupported(w, h) ||
                                vcaps.isSizeSupported(1920, 1080)
                        }.getOrDefault(false)
                        if (supportsPanel) {
                            hwHevc = true
                        }
                    }
                }
            }

            val clampedRate = if (bestPixelRate <= 0L) {
                DEFAULT_PIXEL_RATE
            } else {
                bestPixelRate.coerceIn(MIN_PIXEL_RATE.toLong(), MAX_PIXEL_RATE.toLong()).toInt()
            }
            Capabilities(supportsHardwareHevc = hwHevc, maxDecodingPixelRate = clampedRate)
        }.getOrElse {
            Capabilities(supportsHardwareHevc = false, maxDecodingPixelRate = DEFAULT_PIXEL_RATE)
        }
    }
}
