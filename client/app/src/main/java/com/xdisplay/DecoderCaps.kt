package com.xdisplay

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.util.Log

/**
 * Keeps the requested stream size within what the tablet's H.264 decoder accepts.
 *
 * The host sizes the virtual monitor (and so the stream) from the panel size the tablet reports.
 * Budget tablets often pair a 2K panel with a decoder limited to about 1920x1088; there
 * `AMediaCodec_configure` fails and the screen stays black. H.264 is checked because it is the
 * fallback whenever HEVC cannot be created. Only the size limit is enforced: advertised
 * frame-rate limits are often far below what decoders really do, and would shrink streams
 * that work.
 */
object DecoderCaps {
    private const val TAG = "XDisplay"
    private const val MIME = "video/avc"
    private const val MIN_LONG_SIDE = 1024

    /** Returns `width`x`height`, scaled down (same shape and orientation) if no decoder accepts it. */
    fun fitPanel(width: Int, height: Int): Pair<Int, Int> {
        val caps = try {
            decoderCaps()
        } catch (e: Exception) {
            Log.w(TAG, "Could not query video decoders: $e")
            return width to height
        }
        if (caps.isEmpty()) return width to height

        val portrait = height > width
        val longSide = maxOf(width, height)
        val shortSide = minOf(width, height)
        if (caps.any { supports(it, longSide, shortSide) }) return width to height

        var scale = 0.95
        while (longSide * scale >= MIN_LONG_SIDE) {
            val w = even(longSide * scale)
            val h = even(shortSide * scale)
            if (caps.any { supports(it, w, h) }) {
                Log.i(TAG, "Decoder cannot take ${longSide}x$shortSide; requesting ${w}x$h")
                return if (portrait) h to w else w to h
            }
            scale -= 0.05
        }
        return width to height
    }

    private fun even(v: Double): Int = v.toInt() and 1.inv()

    private fun supports(vc: MediaCodecInfo.VideoCapabilities, w: Int, h: Int): Boolean =
        try {
            vc.isSizeSupported(w, h)
        } catch (_: Exception) {
            false
        }

    /** Hardware H.264 decoders when there are any, else every H.264 decoder. */
    private fun decoderCaps(): List<MediaCodecInfo.VideoCapabilities> {
        val all = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(MIME, ignoreCase = true) } }
        val hardware = all.filter { isHardware(it) }
        return (hardware.ifEmpty { all }).mapNotNull {
            try {
                it.getCapabilitiesForType(MIME).videoCapabilities
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun isHardware(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return info.isHardwareAccelerated
        val name = info.name.lowercase()
        return !name.startsWith("omx.google.") && !name.startsWith("c2.android.")
    }
}
