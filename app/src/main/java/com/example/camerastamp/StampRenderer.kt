package com.example.camerastamp

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface

/**
 * Draws the company name / time / date / day / location stamp (and logo)
 * either directly onto a captured photo, or onto a standalone transparent
 * bitmap (used as a texture overlay when burning the stamp into video frames).
 */
object StampRenderer {

    data class StampData(
        val companyName: String,
        val timeText: String,      // "08.44"
        val dateText: String,      // "05 SEPTEMBER"
        val dayText: String,       // "SABTU"
        val locationText: String,  // full address string
        val logo: Bitmap?
        val mapBitmap: Bitmap? = null
    )

    /** Draws the stamp directly onto a copy of [source] (used for photos). */
    fun applyStamp(source: Bitmap, data: StampData): Bitmap {
        val result = source.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(result)
        drawStamp(canvas, result.width, result.height, data)
        return result
    }

    /** Renders just the stamp onto a transparent bitmap of the given size (used for video overlay). */
    fun renderOverlayBitmap(width: Int, height: Int, data: StampData): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawStamp(canvas, width, height, data)
        return bmp
    }

    private fun textPaint(size: Float, scale: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = size
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        style = Paint.Style.FILL
        // A thin 1px drop shadow keeps text readable on busy/light backgrounds without
        // the thick black outline (or blurry glow) look that was flagged as distracting.
        setShadowLayer(1f * scale, 1f * scale, 1f * scale, Color.argb(190, 0, 0, 0))
    }

    private fun drawStamp(canvas: Canvas, widthPx: Int, heightPx: Int, data: StampData) {
        val w = widthPx.toFloat()
        val h = heightPx.toFloat()

        val scale = minOf(w, h) / 1080f
        val marginX = 32f * scale
        val yellow = Color.parseColor("#FFEB0B")

        val locationFill = textPaint(26f * scale, scale)
        val dayFill = textPaint(34f * scale, scale)
        val timeFill = textPaint(58f * scale, scale)
        val companyFill = textPaint(20f * scale, scale)

        // Wrap location text onto up to 2 lines that fit within the width.
        val maxTextWidth = w - marginX * 2f - 40f * scale
       val locationParts = data.locationText.split("\n", limit = 2)

val addressLine = locationParts.getOrElse(0) { "" }.trim()
val coordinateLine = locationParts.getOrElse(1) { "" }.trim()

val locationLines = listOf(
    addressLine,
    coordinateLine
)
        val lineSpacing = locationFill.textSize * 1.3f
        val reservedLocationLines = 2 // always reserve 2 lines' worth of height, even if only 1 is drawn,
        // so the row above stays at a consistent height whether this call draws the full address
        // (photo / video's static layer) or an empty location (video's per-second clock layer).

        // ---- Layout, bottom-up. Each row uses a fixed line-height gap from the row below it,
        // so rows can never collide regardless of font metrics quirks. ----

        var lineY = h - 36f * scale
        var topmostLineBaselineY = lineY
        for (i in locationLines.indices.reversed()) {
            canvas.drawText(locationLines[i], marginX + 24f * scale, lineY, locationFill)
            topmostLineBaselineY = lineY
            lineY -= lineSpacing
        }

        val y = h - 36f * scale - reservedLocationLines * lineSpacing - 14f * scale

        val dateDayLineHeight = dayFill.textSize * 1.25f

        val dayBaselineY = y
        val dateBaselineY = dayBaselineY - dateDayLineHeight

        // Measure the time text FIRST so the date/day column and divider bar can be
        // positioned to its right — using a fixed offset here was the bug: a wide time
        // string (e.g. "08.44") would run straight through the date/day text.
        val timeWidth = timeFill.measureText(data.timeText)
        val barLeft = marginX + timeWidth + 14f * scale
        val dateDayX = barLeft + 6f * scale + 14f * scale

        canvas.drawText(data.dayText, dateDayX, dayBaselineY, dayFill)
        canvas.drawText(data.dateText, dateDayX, dateBaselineY, dayFill)

        // Big time text shares the day line's baseline (to its left, before the divider bar).
        canvas.drawText(data.timeText, marginX, dayBaselineY, timeFill)

        // Yellow divider bar between time and date/day
        val barTop = dateBaselineY - dayFill.textSize
        val barBottom = dayBaselineY + 6f * scale
        val barPaint = Paint().apply { color = yellow }
        canvas.drawRect(barLeft, barTop, barLeft + 6f * scale, barBottom, barPaint)

        // Company name one line above the date/day block
        val companyBaselineY = dateBaselineY - dateDayLineHeight
        canvas.drawText(data.companyName, marginX, companyBaselineY, companyFill)

        // Location pin marker (simple drawn dot), vertically centered against whichever
        // line actually ended up on top (works whether the address wraps to 1 or 2 lines).
        val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val pinCenterX = marginX + 8f * scale
        val pinCenterY = topmostLineBaselineY - locationFill.textSize * 0.4f
        canvas.drawCircle(pinCenterX, pinCenterY, 8f * scale, pinPaint)

        // Mini map GPS di kanan bawah stamp
data.mapBitmap?.let { map ->
    val shortSide = minOf(w, h)
    val mapSize = shortSide * 0.22f
    val margin = shortSide * 0.026f

    val left = w - mapSize - margin
    val top = h - mapSize - margin

    val destination = android.graphics.RectF(
        left,
        top,
        left + mapSize,
        top + mapSize
    )

    val radius = mapSize * 0.08f

    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isFilterBitmap = true
    }

    canvas.save()

    val clipPath = android.graphics.Path().apply {
        addRoundRect(
            destination,
            radius,
            radius,
            android.graphics.Path.Direction.CW
        )
    }

    canvas.clipPath(clipPath)
    canvas.drawBitmap(map, null, destination, paint)

    canvas.restore()
}
        
        // Logo top-right corner watermark
        data.logo?.let { logo ->
            val logoTargetW = 130f * scale
            val ratio = logoTargetW / logo.width
            val logoTargetH = logo.height * ratio
            val logoRect = Rect(
                (w - logoTargetW - 28f * scale).toInt(),
                (28f * scale).toInt(),
                (w - 28f * scale).toInt(),
                (28f * scale + logoTargetH).toInt()
            )
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { alpha = 235 }
            canvas.drawBitmap(logo, null, logoRect, paint)
        }
    }

    private fun wrapText(text: String, paint: Paint, maxWidth: Float, maxLines: Int): List<String> {
        if (text.isBlank()) return listOf("")
        val words = text.split(" ").filter { it.isNotEmpty() }
        val lines = mutableListOf<String>()
        var current = StringBuilder()

        var i = 0
        while (i < words.size) {
            val word = words[i]
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (paint.measureText(candidate) <= maxWidth) {
                current = StringBuilder(candidate)
                i++
            } else if (current.isEmpty()) {
                current = StringBuilder(word)
                i++
            } else {
                lines.add(current.toString())
                current = StringBuilder()
                if (lines.size == maxLines) break
            }
        }
        if (lines.size < maxLines && current.isNotEmpty()) {
            lines.add(current.toString())
        }

        val consumedWords = lines.joinToString(" ") { it }.split(" ").size
        if (lines.size == maxLines && consumedWords < words.size) {
            var lastLine = lines.last()
            while (paint.measureText("$lastLine…") > maxWidth && lastLine.length > 1) {
                lastLine = lastLine.dropLast(1)
            }
            lines[lines.size - 1] = "$lastLine…"
        }

        return lines.take(maxLines)
    }
}
