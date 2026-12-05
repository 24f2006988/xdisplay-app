package com.xdisplay

import kotlin.math.min

/**
 * Pre-allocated responsive layout geometry for `InkOverlayView`.
 *
 * Uses [LayoutBox] instead of `android.graphics.RectF` so all layout math runs identically on
 * Android devices and pure JVM device-matrix tests with zero per-frame allocations.
 */
class OverlayLayout {
    class LayoutBox(
        var left: Float = 0f,
        var top: Float = 0f,
        var right: Float = 0f,
        var bottom: Float = 0f
    ) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        fun set(l: Float, t: Float, r: Float, b: Float) {
            left = l
            top = t
            right = r
            bottom = b
        }
    }

    // Menu toggle & panel
    val menuToggleBtn = LayoutBox()
    val menuPanel = LayoutBox()
    val clearBtn = LayoutBox()
    val hudToggleBtn = LayoutBox()
    val pinchBtn = LayoutBox()
    val inkFadeBtn = LayoutBox()
    val barrelBtn = LayoutBox()
    val pressureCurveBtn = LayoutBox()
    val penModeBtn = LayoutBox()
    val keysToggleBtn = LayoutBox()
    val settingsBtn = LayoutBox()
    var menuScale: Float = 1f

    // Express Keys Sidebar (10 items; switches to 2x5 columns on short screens)
    val sidebarToggleBtn = LayoutBox()
    val sidebarPanel = LayoutBox()
    val sidebarButtons = Array(10) { LayoutBox() }
    var sidebarScale: Float = 1f
    var sidebarColumns: Int = 1

    // Diagnostic HUD
    val hudCard = LayoutBox()
    var hudScale: Float = 1f

    // Minimap
    val minimap = LayoutBox()

    // Settings Modal
    val modalCard = LayoutBox()
    val modalCloseBtn = LayoutBox()
    val modalApplyBtn = LayoutBox()
    val modalFps60 = LayoutBox()
    val modalFps90 = LayoutBox()
    val modalFps120 = LayoutBox()
    val modalFps144 = LayoutBox()
    val modalBitrateAuto = LayoutBox()
    val modalBitrate15 = LayoutBox()
    val modalBitrate25 = LayoutBox()
    val modalBitrate35 = LayoutBox()
    val modalBitrate50 = LayoutBox()
    val modalTouchAll = LayoutBox()
    val modalTouchPenOnly = LayoutBox()
    val modalTouchScroll = LayoutBox()
    val modalCurveLinear = LayoutBox()
    val modalCurveSoft = LayoutBox()
    val modalCurveFirm = LayoutBox()
    val modalCurveHard = LayoutBox()
    var modalScale: Float = 1f

    // Landing Screen
    var landingScale: Float = 1f

    private val menuGrid = arrayOf(
        clearBtn, hudToggleBtn, pinchBtn, inkFadeBtn,
        barrelBtn, pressureCurveBtn, penModeBtn, keysToggleBtn, settingsBtn
    )

    fun computeMenu(viewW: Float, viewH: Float, density: Float) {
        val margin = min(14f * density, min(viewW, viewH) * 0.03f).coerceAtLeast(4f * density)
        val availW = (viewW - 2f * margin).coerceAtLeast(100f)
        val availH = (viewH - 2f * margin).coerceAtLeast(80f)

        val btnW = min(86f * density, availW * 0.28f)
        val btnH = min(34f * density, availH * 0.14f)
        val rightEdge = viewW - margin
        menuToggleBtn.set(rightEdge - btnW, margin, rightEdge, margin + btnH)

        val useWideGrid = availW >= 682f * density && availH >= 150f * density
        val cols = if (useWideGrid) 5 else 3
        val rows = if (useWideGrid) 2 else 3

        val baseBtnW = 126f * density
        val baseBtnH = 34f * density
        val baseSpacing = 8f * density
        val basePad = 10f * density

        val basePanelW = cols * baseBtnW + (cols - 1) * baseSpacing + 2f * basePad
        val basePanelH = rows * baseBtnH + (rows - 1) * baseSpacing + 2f * basePad
        val availPanelH = (viewH - (menuToggleBtn.bottom + 8f * density) - margin).coerceAtLeast(48f)

        val scale = min(1f, min(availW / basePanelW, availPanelH / basePanelH)).coerceAtLeast(0.45f)
        menuScale = scale

        val optW = baseBtnW * scale
        val optH = baseBtnH * scale
        val spacing = baseSpacing * scale
        val pad = basePad * scale
        val panelW = cols * optW + (cols - 1) * spacing + 2f * pad
        val panelH = rows * optH + (rows - 1) * spacing + 2f * pad

        val panelRight = rightEdge
        val panelLeft = (panelRight - panelW).coerceAtLeast(margin)
        val panelTop = menuToggleBtn.bottom + 8f * scale * density / density
        val clampedTop = panelTop.coerceAtMost((viewH - margin - panelH).coerceAtLeast(margin))
        menuPanel.set(panelLeft, clampedTop, panelLeft + panelW, clampedTop + panelH)

        if (useWideGrid) {
            // Row 1: 4 items (clear, hud, pinch, inkFade); Row 2: 5 items
            val r1Top = clampedTop + pad
            var cx = panelLeft + pad
            for (i in 0..3) {
                menuGrid[i].set(cx, r1Top, cx + optW, r1Top + optH)
                cx += optW + spacing
            }
            val r2Top = r1Top + optH + spacing
            cx = panelLeft + pad
            for (i in 4..8) {
                menuGrid[i].set(cx, r2Top, cx + optW, r2Top + optH)
                cx += optW + spacing
            }
        } else {
            for (i in menuGrid.indices) {
                val r = i / cols
                val c = i % cols
                val l = panelLeft + pad + c * (optW + spacing)
                val t = clampedTop + pad + r * (optH + spacing)
                menuGrid[i].set(l, t, l + optW, t + optH)
            }
        }
    }

    fun computeSidebar(viewW: Float, viewH: Float, density: Float, expanded: Boolean) {
        val margin = min(14f * density, min(viewW, viewH) * 0.03f).coerceAtLeast(4f * density)
        val baseBtnH = 34f * density
        val baseBtnW = 86f * density
        val baseSpacing = 6f * density
        val toggleTop = margin + min(44f * density, viewH * 0.12f)
        val toggleW = if (expanded) min(86f * density, viewW * 0.22f) else min(78f * density, viewW * 0.22f)
        val toggleH = min(baseBtnH, viewH * 0.11f)
        sidebarToggleBtn.set(margin, toggleTop, margin + toggleW, toggleTop + toggleH)

        val panelTop = sidebarToggleBtn.bottom + 8f * density
        val availH = (viewH - panelTop - margin).coerceAtLeast(40f)
        val availW = (viewW - 2f * margin).coerceAtLeast(80f)

        val singleColHeight = 10f * baseBtnH + 9f * baseSpacing + 8f * density
        val cols = if (availH >= singleColHeight) 1 else 2
        val rows = if (cols == 1) 10 else 5
        sidebarColumns = cols

        val basePanelH = rows * baseBtnH + (rows - 1) * baseSpacing + 8f * density
        val basePanelW = cols * baseBtnW + (cols - 1) * baseSpacing + 8f * density
        val scale = min(1f, min(availH / basePanelH, availW / basePanelW)).coerceAtLeast(0.45f)
        sidebarScale = scale

        val btnH = baseBtnH * scale
        val btnW = baseBtnW * scale
        val spacing = baseSpacing * scale
        val pad = 4f * density * scale

        val panelW = cols * btnW + (cols - 1) * spacing + 2f * pad
        val panelH = rows * btnH + (rows - 1) * spacing + 2f * pad
        sidebarPanel.set(margin, panelTop, margin + panelW, panelTop + panelH)

        for (i in sidebarButtons.indices) {
            val col = i / rows
            val row = i % rows
            val l = margin + pad + col * (btnW + spacing)
            val t = panelTop + pad + row * (btnH + spacing)
            sidebarButtons[i].set(l, t, l + btnW, t + btnH)
        }
    }

    fun computeHud(viewW: Float, viewH: Float, density: Float) {
        val margin = min(20f * density, min(viewW, viewH) * 0.04f)
        val availW = (viewW - 2f * margin).coerceAtLeast(160f)
        val availH = (viewH - 2f * margin).coerceAtLeast(120f)
        val baseW = 420f * density
        val baseH = 305f * density
        val scale = min(1f, min(availW / baseW, availH / baseH)).coerceAtLeast(0.45f)
        hudScale = scale
        val left = min(24f * density, margin)
        val top = min(20f * density, margin)
        hudCard.set(left, top, left + baseW * scale, top + baseH * scale)
    }

    fun computeMinimap(viewW: Float, viewH: Float, density: Float) {
        if (viewW <= 0f || viewH <= 0f) return
        val margin = min(20f * density, min(viewW, viewH) * 0.04f)
        val mapW = min(180f * density, viewW * 0.25f)
        val mapH = (mapW * viewH / viewW).coerceAtMost(viewH * 0.35f)
        minimap.set(viewW - margin - mapW, viewH - margin - mapH, viewW - margin, viewH - margin)
    }

    fun computeSettingsModal(viewW: Float, viewH: Float, density: Float) {
        val outerMargin = 20f * density
        val availW = (viewW - outerMargin).coerceAtLeast(200f)
        val availH = (viewH - outerMargin).coerceAtLeast(160f)
        val baseW = 560f * density
        val baseH = 424f * density
        val scale = min(1f, min(availW / baseW, availH / baseH)).coerceAtLeast(0.42f)
        modalScale = scale
        val s = density * scale

        val modalW = 560f * s
        val modalH = 424f * s
        val modalLeft = (viewW - modalW) / 2f
        val modalTop = (viewH - modalH) / 2f
        modalCard.set(modalLeft, modalTop, modalLeft + modalW, modalTop + modalH)

        modalCloseBtn.set(
            modalCard.right - 52f * s,
            modalTop + 8f * s,
            modalCard.right - 8f * s,
            modalTop + 48f * s
        )

        var curY = modalTop + 66f * s
        val chipH = 34f * s
        val chipSpacing = 10f * s
        val contentLeft = modalLeft + 24f * s

        // 1. FPS (4 chips: 60, 90, 120, 144)
        val fpsChipW = 90f * s
        modalFps60.set(contentLeft, curY, contentLeft + fpsChipW, curY + chipH)
        modalFps90.set(modalFps60.right + chipSpacing, curY, modalFps60.right + chipSpacing + fpsChipW, curY + chipH)
        modalFps120.set(modalFps90.right + chipSpacing, curY, modalFps90.right + chipSpacing + fpsChipW, curY + chipH)
        modalFps144.set(modalFps120.right + chipSpacing, curY, modalFps120.right + chipSpacing + fpsChipW, curY + chipH)
        curY += chipH + 24f * s

        // 2. Bitrate (5 chips: AUTO, 15, 25, 35, 50)
        val bitChipW = 94f * s
        modalBitrateAuto.set(contentLeft, curY, contentLeft + bitChipW, curY + chipH)
        modalBitrate15.set(modalBitrateAuto.right + chipSpacing, curY, modalBitrateAuto.right + chipSpacing + bitChipW, curY + chipH)
        modalBitrate25.set(modalBitrate15.right + chipSpacing, curY, modalBitrate15.right + chipSpacing + bitChipW, curY + chipH)
        modalBitrate35.set(modalBitrate25.right + chipSpacing, curY, modalBitrate25.right + chipSpacing + bitChipW, curY + chipH)
        modalBitrate50.set(modalBitrate35.right + chipSpacing, curY, modalBitrate35.right + chipSpacing + bitChipW, curY + chipH)
        curY += chipH + 24f * s

        // 3. Touch & Gesture Mode (3 chips)
        val touchChipW = 135f * s
        modalTouchAll.set(contentLeft, curY, contentLeft + touchChipW, curY + chipH)
        modalTouchPenOnly.set(modalTouchAll.right + chipSpacing, curY, modalTouchAll.right + chipSpacing + touchChipW, curY + chipH)
        modalTouchScroll.set(modalTouchPenOnly.right + chipSpacing, curY, modalTouchPenOnly.right + chipSpacing + touchChipW, curY + chipH)
        curY += chipH + 24f * s

        // 4. Pressure Curve (4 chips)
        val curveChipW = 90f * s
        modalCurveLinear.set(contentLeft, curY, contentLeft + curveChipW, curY + chipH)
        modalCurveSoft.set(modalCurveLinear.right + chipSpacing, curY, modalCurveLinear.right + chipSpacing + curveChipW, curY + chipH)
        modalCurveFirm.set(modalCurveSoft.right + chipSpacing, curY, modalCurveSoft.right + chipSpacing + curveChipW, curY + chipH)
        modalCurveHard.set(modalCurveFirm.right + chipSpacing, curY, modalCurveFirm.right + chipSpacing + curveChipW, curY + chipH)
        curY += chipH + 24f * s

        // 5. Apply CTA button
        val applyW = modalW - 48f * s
        val applyH = 42f * s
        modalApplyBtn.set(contentLeft, curY, contentLeft + applyW, curY + applyH)
    }

    fun computeLandingScale(viewW: Float, viewH: Float, density: Float): Float {
        val availW = (viewW - 32f * density).coerceAtLeast(160f)
        val availH = (viewH - 32f * density).coerceAtLeast(140f)
        landingScale = min(1f, min(availW / (520f * density), availH / (360f * density))).coerceAtLeast(0.45f)
        return landingScale
    }
}
