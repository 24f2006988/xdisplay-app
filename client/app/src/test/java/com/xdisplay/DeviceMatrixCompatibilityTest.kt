package com.xdisplay

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/**
 * Extensive multi-device compatibility test matrix across 31 real-world Android tablets,
 * foldables, phones, budget devices, and split-screen configurations.
 */
class DeviceMatrixCompatibilityTest {

    data class DeviceProfile(
        val manufacturer: String,
        val model: String,
        val widthPx: Int,
        val heightPx: Int,
        val density: Float,
        val rawRefreshHz: Float,
        val expectedSnappedHz: Int,
        val isFoldableOrSplit: Boolean = false
    )

    private val deviceMatrix = listOf(
        // Samsung Galaxy Tab & Phone/Foldable family
        DeviceProfile("Samsung", "Galaxy Tab S10 Ultra", 2960, 1848, 2.0f, 119.88f, 120),
        DeviceProfile("Samsung", "Galaxy Tab S9+", 2800, 1752, 2.0f, 120.0f, 120),
        DeviceProfile("Samsung", "Galaxy Tab S9", 2560, 1600, 2.0f, 120.0f, 120),
        DeviceProfile("Samsung", "Galaxy Tab S9 FE", 2304, 1440, 2.0f, 89.99f, 90),
        DeviceProfile("Samsung", "Galaxy Tab A9+", 1920, 1200, 1.5f, 90.0f, 90),
        DeviceProfile("Samsung", "Galaxy Tab A9 8.7", 1340, 800, 1.25f, 59.94f, 60),
        DeviceProfile("Samsung", "Galaxy Tab S6 Lite", 2000, 1200, 1.5f, 60.0f, 60),
        DeviceProfile("Samsung", "Galaxy Z Fold 6 (Unfolded)", 2160, 1856, 2.5f, 120.0f, 120, isFoldableOrSplit = true),
        DeviceProfile("Samsung", "Galaxy Z Fold 6 (Cover)", 2376, 968, 2.5f, 120.0f, 120, isFoldableOrSplit = true),
        DeviceProfile("Samsung", "Galaxy S24", 2340, 1080, 2.75f, 119.88f, 120),

        // Xiaomi / Redmi / POCO family
        DeviceProfile("Xiaomi", "Xiaomi Pad 7 / 6S Pro", 3200, 2136, 2.25f, 143.99f, 144),
        DeviceProfile("Xiaomi", "Xiaomi Pad 6", 2880, 1800, 2.0f, 144.0f, 144),
        DeviceProfile("Xiaomi", "Redmi Pad Pro", 2560, 1600, 2.0f, 120.0f, 120),
        DeviceProfile("Xiaomi", "Redmi Pad SE 11", 1920, 1200, 1.5f, 90.0f, 90),
        DeviceProfile("Xiaomi", "Redmi Pad SE 8.7", 1340, 800, 1.25f, 90.0f, 90),

        // OnePlus / OPPO / Realme family
        DeviceProfile("OnePlus", "OnePlus Pad 2", 3000, 2120, 2.25f, 144.0f, 144),
        DeviceProfile("OnePlus", "OnePlus Pad", 2800, 2000, 2.0f, 144.0f, 144),
        DeviceProfile("OnePlus", "OnePlus Pad Go", 2408, 1720, 2.0f, 90.0f, 90),

        // Google Pixel family
        DeviceProfile("Google", "Pixel Tablet", 2560, 1600, 2.0f, 60.0f, 60),
        DeviceProfile("Google", "Pixel 9", 2424, 1080, 2.625f, 120.0f, 120),

        // Lenovo family
        DeviceProfile("Lenovo", "Tab P12", 2944, 1840, 2.0f, 60.0f, 60),
        DeviceProfile("Lenovo", "Tab P11 Pro Gen 2", 2560, 1536, 2.0f, 120.0f, 120),
        DeviceProfile("Lenovo", "Legion Y700", 2560, 1600, 2.0f, 165.0f, 144),
        DeviceProfile("Lenovo", "Tab M8", 1280, 800, 1.33f, 60.0f, 60),

        // Amazon / Huawei / Nokia / Sony / Edge viewports
        DeviceProfile("Amazon", "Fire Max 11", 2000, 1200, 1.5f, 60.0f, 60),
        DeviceProfile("Amazon", "Fire HD 8", 1280, 800, 1.33f, 60.0f, 60),
        DeviceProfile("Huawei", "MatePad Pro 13.2", 2880, 1920, 2.0f, 144.0f, 144),
        DeviceProfile("Nokia", "T21", 2000, 1200, 1.5f, 60.0f, 60),
        DeviceProfile("Sony", "Xperia 1 VI", 2340, 1080, 2.5f, 120.0f, 120),
        DeviceProfile("Generic", "Compact 5.8-inch Phone", 1280, 640, 2.0f, 60.0f, 60),
        DeviceProfile("Generic", "Split-screen Half Tablet", 1280, 1600, 2.0f, 120.0f, 120, isFoldableOrSplit = true)
    )

    private fun assertInBounds(label: String, box: OverlayLayout.LayoutBox, w: Float, h: Float) {
        assertTrue("$label width <= 0 (${box.width}) on ${w}x$h", box.width > 1f)
        assertTrue("$label height <= 0 (${box.height}) on ${w}x$h", box.height > 1f)
        assertTrue("$label left=${box.left} < 0 on ${w}x$h", box.left >= -0.5f)
        assertTrue("$label top=${box.top} < 0 on ${w}x$h", box.top >= -0.5f)
        assertTrue("$label right=${box.right} > $w on ${w}x$h", box.right <= w + 0.5f)
        assertTrue("$label bottom=${box.bottom} > $h on ${w}x$h", box.bottom <= h + 0.5f)
    }

    private fun assertNoOverlap(label: String, boxes: List<OverlayLayout.LayoutBox>) {
        for (i in boxes.indices) {
            for (j in i + 1 until boxes.size) {
                val a = boxes[i]
                val b = boxes[j]
                val overlapX = a.left < b.right - 0.5f && a.right > b.left + 0.5f
                val overlapY = a.top < b.bottom - 0.5f && a.bottom > b.top + 0.5f
                assertFalse("$label overlap between box $i and box $j", overlapX && overlapY)
            }
        }
    }

    @Test
    fun allDeviceProfilesProduceInBoundsNonOverlappingLayouts() {
        assertTrue("Expected at least 30 device profiles", deviceMatrix.size >= 30)
        val layout = OverlayLayout()

        for (dev in deviceMatrix) {
            val w = dev.widthPx.toFloat()
            val h = dev.heightPx.toFloat()
            val d = dev.density
            val id = "${dev.manufacturer} ${dev.model} (${dev.widthPx}x${dev.heightPx}@${d}x)"

            // 1. Refresh rate & landscape size normalization
            assertEquals("$id snapped Hz", dev.expectedSnappedHz, DeviceCapabilities.snapRefreshRate(dev.rawRefreshHz))
            val (lw, lh) = DeviceCapabilities.normalizeLandscapeSize(dev.heightPx, dev.widthPx)
            assertTrue("$id landscape normalization failed", lw >= lh)

            // 2. Menu toggle & 9-button menu panel
            layout.computeMenu(w, h, d)
            assertInBounds("$id menuToggle", layout.menuToggleBtn, w, h)
            assertInBounds("$id menuPanel", layout.menuPanel, w, h)
            val menuButtons = listOf(
                layout.clearBtn, layout.hudToggleBtn, layout.pinchBtn, layout.inkFadeBtn,
                layout.barrelBtn, layout.pressureCurveBtn, layout.penModeBtn,
                layout.keysToggleBtn, layout.settingsBtn
            )
            menuButtons.forEachIndexed { idx, box ->
                assertInBounds("$id menuBtn[$idx]", box, w, h)
            }
            assertNoOverlap("$id menuButtons", menuButtons)

            // 3. Settings modal (including 144 Hz chip)
            layout.computeSettingsModal(w, h, d)
            assertInBounds("$id modalCard", layout.modalCard, w, h)
            val modalInteractive = listOf(
                layout.modalCloseBtn,
                layout.modalFps60, layout.modalFps90, layout.modalFps120, layout.modalFps144,
                layout.modalBitrateAuto, layout.modalBitrate15, layout.modalBitrate25,
                layout.modalBitrate35, layout.modalBitrate50,
                layout.modalTouchAll, layout.modalTouchPenOnly, layout.modalTouchScroll,
                layout.modalCurveLinear, layout.modalCurveSoft, layout.modalCurveFirm, layout.modalCurveHard,
                layout.modalApplyBtn
            )
            modalInteractive.forEachIndexed { idx, box ->
                assertInBounds("$id modalItem[$idx]", box, w, h)
            }
            assertNoOverlap("$id modalItems", modalInteractive)

            // 4. Express keys sidebar (10 keys, auto 1-col or 2-col)
            layout.computeSidebar(w, h, d, expanded = true)
            assertInBounds("$id sidebarToggle", layout.sidebarToggleBtn, w, h)
            assertInBounds("$id sidebarPanel", layout.sidebarPanel, w, h)
            layout.sidebarButtons.forEachIndexed { idx, box ->
                assertInBounds("$id sidebarBtn[$idx]", box, w, h)
            }
            assertNoOverlap("$id sidebarButtons", layout.sidebarButtons.toList())

            // 5. Diagnostic HUD & Minimap & Landing scale
            layout.computeHud(w, h, d)
            assertInBounds("$id hudCard", layout.hudCard, w, h)

            layout.computeMinimap(w, h, d)
            assertInBounds("$id minimap", layout.minimap, w, h)

            val landingScale = layout.computeLandingScale(w, h, d)
            assertTrue("$id landingScale=$landingScale out of range", landingScale in 0.45f..1.0f)
        }
    }

    @Test
    fun viewportCoordinateRoundTripAcrossMatchedAndLetterboxedStreams() {
        val rect = FloatArray(4)
        val streamModes = listOf(
            3200 to 2136, // 3:2
            2560 to 1600, // 16:10
            1920 to 1080, // 16:9 host fallback
            2048 to 1536, // 4:3
            2400 to 1080  // 20:9
        )
        val zoomLevels = listOf(1.0f, 2.5f, 5.0f)

        for (dev in deviceMatrix) {
            val viewW = dev.widthPx.toFloat()
            val viewH = dev.heightPx.toFloat()
            for ((sw, sh) in streamModes) {
                InputMath.computeVideoRect(viewW, viewH, sw, sh, rect)
                val vLeft = rect[0]
                val vTop = rect[1]
                val vW = rect[2] - rect[0]
                val vH = rect[3] - rect[1]
                assertTrue(vLeft >= 0f && vTop >= 0f && vW > 0f && vH > 0f)
                assertTrue(rect[2] <= viewW + 0.5f && rect[3] <= viewH + 0.5f)

                for (zoom in zoomLevels) {
                    val panX = if (zoom > 1f) -viewW * 0.25f else 0f
                    val panY = if (zoom > 1f) -viewH * 0.20f else 0f
                    for (nx in listOf(0.05f, 0.5f, 0.95f)) {
                        for (ny in listOf(0.05f, 0.5f, 0.95f)) {
                            val (sx, sy) = InputMath.normToScreen(nx, ny, vLeft, vTop, vW, vH, zoom, panX, panY)
                            val (rnx, rny) = InputMath.screenToNorm(sx, sy, vLeft, vTop, vW, vH, zoom, panX, panY)
                            assertEquals("X roundtrip ${dev.model} ${sw}x$sh zoom=$zoom", nx, rnx, 1e-4f)
                            assertEquals("Y roundtrip ${dev.model} ${sw}x$sh zoom=$zoom", ny, rny, 1e-4f)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun softwareCodecDetectionHandlesAllOemDecoderNames() {
        // Software decoders (must be rejected for HW HEVC check)
        assertTrue(DeviceCapabilities.isSoftwareCodecName("OMX.google.hevc.decoder"))
        assertTrue(DeviceCapabilities.isSoftwareCodecName("c2.android.hevc.decoder"))
        assertTrue(DeviceCapabilities.isSoftwareCodecName("c2.android.avc.decoder"))
        assertTrue(DeviceCapabilities.isSoftwareCodecName("OMX.SEC.hevc.sw.dec"))
        assertTrue(DeviceCapabilities.isSoftwareCodecName("c2.mtk.sw.hevc.decoder"))
        assertTrue(DeviceCapabilities.isSoftwareCodecName("OMX.ffmpeg.h264.decoder"))

        // Hardware decoders across Qualcomm, Samsung Exynos, MediaTek, Unisoc, HiSilicon/Kirin, Intel/Goldfish
        assertFalse(DeviceCapabilities.isSoftwareCodecName("OMX.qcom.video.decoder.hevc"))
        assertFalse(DeviceCapabilities.isSoftwareCodecName("c2.qti.hevc.decoder"))
        assertFalse(DeviceCapabilities.isSoftwareCodecName("OMX.Exynos.hevc.dec"))
        assertFalse(DeviceCapabilities.isSoftwareCodecName("c2.exynos.hevc.decoder"))
        assertFalse(DeviceCapabilities.isSoftwareCodecName("OMX.MTK.VIDEO.DECODER.HEVC"))
        assertFalse(DeviceCapabilities.isSoftwareCodecName("c2.mtk.hevc.decoder"))
        assertFalse(DeviceCapabilities.isSoftwareCodecName("OMX.sprd.hevc.decoder"))
        assertFalse(DeviceCapabilities.isSoftwareCodecName("c2.unisoc.hevc.decoder"))
        assertFalse(DeviceCapabilities.isSoftwareCodecName("OMX.hisi.video.decoder.hevc"))
    }

    @Test
    fun refreshRateSnappingAndIpv4ValidationHandleEdgeCases() {
        assertEquals(60, DeviceCapabilities.snapRefreshRate(Float.NaN))
        assertEquals(60, DeviceCapabilities.snapRefreshRate(-10f))
        assertEquals(60, DeviceCapabilities.snapRefreshRate(59.94f))
        assertEquals(90, DeviceCapabilities.snapRefreshRate(89.9f))
        assertEquals(120, DeviceCapabilities.snapRefreshRate(119.88f))
        assertEquals(144, DeviceCapabilities.snapRefreshRate(143.99f))
        assertEquals(144, DeviceCapabilities.snapRefreshRate(240f))

        assertTrue(DeviceCapabilities.isValidIpv4Address("192.168.1.20"))
        assertTrue(DeviceCapabilities.isValidIpv4Address("10.0.0.1"))
        assertTrue(DeviceCapabilities.isValidIpv4Address("172.16.254.254"))
        assertFalse(DeviceCapabilities.isValidIpv4Address(""))
        assertFalse(DeviceCapabilities.isValidIpv4Address("192.168.1"))
        assertFalse(DeviceCapabilities.isValidIpv4Address("192.168.01.20"))
        assertFalse(DeviceCapabilities.isValidIpv4Address("192.168.1.256"))
        assertFalse(DeviceCapabilities.isValidIpv4Address("192.168.1.20 "))
        assertFalse(DeviceCapabilities.isValidIpv4Address("my-pc.local"))
    }

    @Test
    fun stylusPressureCurvesAndSphericalTiltMathAreSafe() {
        for (curve in PressureCurve.values()) {
            assertEquals(0f, InputMath.applyPressureCurve(0f, curve), 1e-6f)
            assertEquals(0f, InputMath.applyPressureCurve(-0.5f, curve), 1e-6f)
            assertEquals(0f, InputMath.applyPressureCurve(Float.NaN, curve), 1e-6f)
            assertEquals(1f, InputMath.applyPressureCurve(1.4f, curve), 1e-6f)
            val mid = InputMath.applyPressureCurve(0.5f, curve)
            assertTrue(mid in 0.01f..0.99f)
        }
        // SOFT gives higher output than HARD at 50% physical force
        assertTrue(
            InputMath.applyPressureCurve(0.5f, PressureCurve.SOFT) >
                InputMath.applyPressureCurve(0.5f, PressureCurve.HARD)
        )

        // Vertical pen (tilt = 0) -> (0, 0)
        val (tx0, ty0) = InputMath.sphericalTiltToCartesian(0f, 0f)
        assertEquals(0f, tx0, 1e-4f)
        assertEquals(0f, ty0, 1e-4f)

        // 45 deg tilt straight forward (orient = 0) -> (0, +45)
        val (txFwd, tyFwd) = InputMath.sphericalTiltToCartesian((Math.PI / 4).toFloat(), 0f)
        assertEquals(0f, txFwd, 0.05f)
        assertEquals(45f, tyFwd, 0.05f)

        // 30 deg tilt right (orient = -PI/2) -> (+30, 0)
        val (txRight, tyRight) = InputMath.sphericalTiltToCartesian((Math.PI / 6).toFloat(), (-Math.PI / 2).toFloat())
        assertEquals(30f, txRight, 0.05f)
        assertTrue(abs(tyRight) < 0.05f)

        // Non-finite inputs never produce NaN
        val (txNan, tyNan) = InputMath.sphericalTiltToCartesian(Float.NaN, Float.POSITIVE_INFINITY)
        assertEquals(0f, txNan, 1e-6f)
        assertEquals(0f, tyNan, 1e-6f)
    }

    @Test
    fun networkUtilsClassifiesOemUsbTetheringAndTunnelsAccurately() {
        // USB tethering interface names across Android OEMs
        assertTrue(NetworkUtils.isUsbTetherName("rndis0"))
        assertTrue(NetworkUtils.isUsbTetherName("ncm0"))
        assertTrue(NetworkUtils.isUsbTetherName("usb0"))
        assertFalse(NetworkUtils.isUsbTetherName("wlan0"))
        assertFalse(NetworkUtils.isUsbTetherName("eth0"))

        // Cellular & VPN tunnels across Qualcomm, MediaTek, Samsung, Unisoc, WireGuard, Bluetooth PAN
        for (iface in listOf(
            "rmnet_data0", "r_rmnet_data0", "ccmni0", "seth_lte0", "pdp0",
            "wwan0", "epdg0", "iwlan0", "clat4", "v4-rmnet0", "tun0",
            "wg0", "ppp0", "ipsec0", "tailscale0", "p2p0", "bt-pan", "dummy0"
        )) {
            assertTrue("Expected cellular/tunnel rejection for $iface", NetworkUtils.isCellularOrTunnel(iface))
        }
        assertFalse(NetworkUtils.isCellularOrTunnel("wlan0"))
        assertFalse(NetworkUtils.isCellularOrTunnel("rndis0"))
        assertFalse(NetworkUtils.isCellularOrTunnel("ncm0"))

        // Directed broadcast math across common Android tether / Wi-Fi masks
        assertEquals("192.168.42.255", NetworkUtils.computeBroadcast(byteArrayOf(192.toByte(), 168.toByte(), 42, 129.toByte()), 24))
        assertEquals("10.0.1.255", NetworkUtils.computeBroadcast(byteArrayOf(10, 0, 0, 5), 23))
        assertEquals("172.16.255.255", NetworkUtils.computeBroadcast(byteArrayOf(172.toByte(), 16, 4, 20), 16))
        assertEquals("192.168.100.3", NetworkUtils.computeBroadcast(byteArrayOf(192.toByte(), 168.toByte(), 100, 1), 30))
    }
}
