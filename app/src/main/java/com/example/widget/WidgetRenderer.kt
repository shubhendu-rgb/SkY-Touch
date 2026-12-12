package com.example.widget

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.os.BatteryManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Draws a [WidgetLayout]. The same code paints the home-screen bitmap and the editor preview,
 * so what you see while editing is what the widget shows.
 *
 * Supports: solid / gradient fills, shadows and glow, text outlines, shapes, progress bars and rings,
 * letter spacing, and mixed styles inside one text (see [parseRich] and [expandTokens]).
 *
 * @param dp pixels per dp for the surface being drawn (used for corner radius, strokes and shadows).
 */
object WidgetRenderer {

    private val typefaces = HashMap<String, Typeface>()

    private fun typeface(
        context: Context, c: WidgetComponent, bold: Boolean, italic: Boolean, light: Boolean
    ): Typeface {
        val style = when {
            bold && italic -> Typeface.BOLD_ITALIC
            bold -> Typeface.BOLD
            italic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        if (c.customFont.isNotBlank()) {
            val custom = WidgetAssets.typeface(context, c.customFont)
            if (custom != null) {
                val key = "custom:${c.customFont}/$style"
                synchronized(typefaces) {
                    return typefaces.getOrPut(key) { Typeface.create(custom, style) }
                }
            }
            // file missing or unreadable: fall through to the built-in font
        }
        // "light" only changes the weight of the built-in sans fonts
        val family = if (light && c.font.family.startsWith("sans-serif")) "sans-serif-light" else c.font.family
        val key = "$family/$style"
        synchronized(typefaces) {
            return typefaces.getOrPut(key) {
                Typeface.create(Typeface.create(family, Typeface.NORMAL), style)
            }
        }
    }

    /**
     * Calculates the exact bounding box for each component in pixels on the target canvas.
     * When [WidgetLayout.autoAdjust] is true, adjusts component size and distance proportionally
     * according to the widget's actual dimensions on the launcher, while allowing full-bleed backgrounds
     * to fill the widget container completely.
     */
    fun computeComponentBoxes(
        layout: WidgetLayout, widthPx: Float, heightPx: Float, dp: Float
    ): Map<String, RectF> {
        val baseW = if (layout.baseWidthDp > 0f) layout.baseWidthDp * dp else widthPx
        val baseH = if (layout.baseHeightDp > 0f) layout.baseHeightDp * dp else heightPx

        val scale = if (layout.autoAdjust && baseW > 0f && baseH > 0f) {
            minOf(widthPx / baseW, heightPx / baseH)
        } else 1f

        val offsetX = if (layout.autoAdjust) (widthPx - baseW * scale) / 2f else 0f
        val offsetY = if (layout.autoAdjust) (heightPx - baseH * scale) / 2f else 0f

        val map = HashMap<String, RectF>()
        for (c in layout.components) {
            if (!c.visible) continue
            val isFullBg = c.type == ComponentType.BACKGROUND && c.w >= 0.95f && c.h >= 0.95f
            val rect = if (isFullBg) {
                // Background fills 100% of the launcher widget bounds to match launcher dimensions exactly
                RectF(0f, 0f, widthPx, heightPx)
            } else if (layout.autoAdjust) {
                // Auto-adjust component position, size and distance proportionally with launcher resizing
                RectF(
                    offsetX + c.x * baseW * scale,
                    offsetY + c.y * baseH * scale,
                    offsetX + (c.x + c.w) * baseW * scale,
                    offsetY + (c.y + c.h) * baseH * scale
                )
            } else {
                RectF(c.x * widthPx, c.y * heightPx, (c.x + c.w) * widthPx, (c.y + c.h) * heightPx)
            }
            map[c.id] = rect
        }
        return map
    }

    fun renderBitmap(
        context: Context, layout: WidgetLayout, widthPx: Int, heightPx: Int, dp: Float,
        now: Long = System.currentTimeMillis(), placeholders: Boolean = false
    ): Bitmap {
        val bmp = Bitmap.createBitmap(widthPx.coerceAtLeast(1), heightPx.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        draw(Canvas(bmp), context, layout, widthPx.toFloat(), heightPx.toFloat(), dp, now, placeholders)
        return bmp
    }

    fun draw(
        canvas: Canvas, context: Context, layout: WidgetLayout,
        widthPx: Float, heightPx: Float, dp: Float, now: Long,
        placeholders: Boolean = false
    ) {
        val dark = DynamicColors.isDark(context, layout.theme)
        val battery by lazy(LazyThreadSafetyMode.NONE) { batteryLevel(context) }

        val boxes = computeComponentBoxes(layout, widthPx, heightPx, dp)

        for (c in layout.components) {
            if (!c.visible) continue
            val box = boxes[c.id] ?: continue
            val color = DynamicColors.resolve(context, c.color, dark)

            when (c.type) {
                ComponentType.BACKGROUND, ComponentType.SHAPE ->
                    drawShape(canvas, context, c, color, box, dp, dark)

                ComponentType.IMAGE ->
                    drawImage(canvas, context, c, color, box.left, box.top, box.width(), box.height(), dp, placeholders)

                ComponentType.BAR ->
                    drawBar(canvas, context, c, color, box, dp, dark, progressOf(c, battery))

                ComponentType.RING ->
                    drawRing(canvas, context, c, color, box, dp, dark, progressOf(c, battery))

                else -> drawText(canvas, context, c, color, box, dp, dark, now, battery)
            }
        }
    }

    // ───────────────────────────── gradients, shadows ─────────────────────────────

    /** Builds the gradient shader for [box]. [startColor] is the component colour, [endColor] the second colour. */
    private fun gradientShader(
        g: GradientSpec, startColor: Int, endColor: Int, box: RectF,
        sweepFraction: Float = 1f, sweepRotationDeg: Float = 0f
    ): Shader {
        val cx = box.centerX()
        val cy = box.centerY()
        val w = box.width().coerceAtLeast(1f)
        val h = box.height().coerceAtLeast(1f)
        return when (g.kind) {
            GradientKind.LINEAR -> {
                val rad = Math.toRadians(g.angleDeg.toDouble())
                val dx = cos(rad).toFloat()
                val dy = sin(rad).toFloat()
                // half the length of the box measured along the gradient direction
                val half = (abs(dx) * w + abs(dy) * h) / 2f
                LinearGradient(
                    cx - dx * half, cy - dy * half, cx + dx * half, cy + dy * half,
                    startColor, endColor, Shader.TileMode.CLAMP
                )
            }
            GradientKind.RADIAL -> RadialGradient(
                cx, cy, max(w, h) / 2f, startColor, endColor, Shader.TileMode.CLAMP
            )
            GradientKind.SWEEP -> {
                val f = sweepFraction.coerceIn(0.001f, 1f)
                val sweep = SweepGradient(
                    cx, cy,
                    intArrayOf(startColor, endColor, endColor),
                    floatArrayOf(0f, f, 1f)
                )
                // default angle (90) means "no extra turn", so a ring's gradient starts exactly where its arc starts
                sweep.setLocalMatrix(Matrix().apply { setRotate(sweepRotationDeg + (g.angleDeg - 90f), cx, cy) })
                sweep
            }
        }
    }

    /** Solid colour, or the component's gradient when it is switched on. */
    private fun applyFill(
        paint: Paint, context: Context, c: WidgetComponent, color: Int, box: RectF, dark: Boolean,
        sweepFraction: Float = 1f, sweepRotationDeg: Float = 0f
    ) {
        paint.color = color
        paint.shader = if (c.gradient.enabled) {
            val end = DynamicColors.resolve(context, c.gradient.end, dark)
            // the gradient follows the component's transparency too
            val endWithAlpha = Color.argb(
                (Color.alpha(end) * c.color.alpha.coerceIn(0f, 1f)).toInt().coerceIn(0, 255),
                Color.red(end), Color.green(end), Color.blue(end)
            )
            gradientShader(c.gradient, color, endWithAlpha, box, sweepFraction, sweepRotationDeg)
        } else null
    }

    private fun applyShadow(paint: Paint, context: Context, c: WidgetComponent, dp: Float, dark: Boolean) {
        val s = c.shadow
        if (s.enabled) {
            paint.setShadowLayer(
                (s.radiusDp * dp).coerceAtLeast(0.01f), s.dxDp * dp, s.dyDp * dp,
                DynamicColors.resolve(context, s.color, dark)
            )
        } else paint.clearShadowLayer()
    }

    // ───────────────────────────── shapes (background, shape) ─────────────────────────────

    private fun drawShape(
        canvas: Canvas, context: Context, c: WidgetComponent, color: Int, box: RectF, dp: Float, dark: Boolean
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.style = Paint.Style.FILL
        applyFill(paint, context, c, color, box, dark)
        if (c.type == ComponentType.SHAPE) applyShadow(paint, context, c, dp, dark)

        val oval = c.type == ComponentType.SHAPE && c.shape == ShapeKind.OVAL
        val r = (c.cornerDp * dp).coerceAtMost(min(box.width(), box.height()) / 2f)
        if (oval) canvas.drawOval(box, paint) else canvas.drawRoundRect(box, r, r, paint)

        if (c.outline.enabled && c.outline.widthDp > 0f) {
            val sw = c.outline.widthDp * dp
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG)
            stroke.style = Paint.Style.STROKE
            stroke.strokeWidth = sw
            stroke.color = DynamicColors.resolve(context, c.outline.color, dark)
            // keep the border inside the box so it never gets cut off at the widget edge
            val inset = RectF(box.left + sw / 2f, box.top + sw / 2f, box.right - sw / 2f, box.bottom - sw / 2f)
            if (inset.width() > 0f && inset.height() > 0f) {
                if (oval) canvas.drawOval(inset, stroke)
                else {
                    val ir = (r - sw / 2f).coerceAtLeast(0f)
                    canvas.drawRoundRect(inset, ir, ir, stroke)
                }
            }
        }
    }

    // ───────────────────────────── progress bar / ring ─────────────────────────────

    private fun progressOf(c: WidgetComponent, batteryPercent: Int): Float =
        when (c.progressSource) {
            ProgressSource.BATTERY -> if (batteryPercent < 0) 0f else batteryPercent / 100f
            ProgressSource.MANUAL -> c.progress
        }.coerceIn(0f, 1f)

    private fun drawBar(
        canvas: Canvas, context: Context, c: WidgetComponent, color: Int, box: RectF,
        dp: Float, dark: Boolean, progress: Float
    ) {
        val r = if (c.roundCaps) box.height() / 2f
        else (c.cornerDp * dp).coerceAtMost(min(box.width(), box.height()) / 2f)

        if (c.showTrack) {
            val track = Paint(Paint.ANTI_ALIAS_FLAG)
            track.style = Paint.Style.FILL
            track.color = DynamicColors.resolve(context, c.trackColor, dark)
            canvas.drawRoundRect(box, r, r, track)
        }

        val fillW = box.width() * progress
        if (fillW <= 0.5f) return
        val fillBox = RectF(box.left, box.top, box.left + fillW, box.bottom)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        fill.style = Paint.Style.FILL
        // the gradient spans the whole bar, so the colour at a given spot doesn't change as the level changes
        applyFill(fill, context, c, color, box, dark)
        applyShadow(fill, context, c, dp, dark)
        val fr = min(r, fillW / 2f)
        canvas.drawRoundRect(fillBox, fr, fr, fill)
    }

    private fun drawRing(
        canvas: Canvas, context: Context, c: WidgetComponent, color: Int, box: RectF,
        dp: Float, dark: Boolean, progress: Float
    ) {
        val d = min(box.width(), box.height())
        if (d <= 2f) return
        val cx = box.centerX()
        val cy = box.centerY()
        val thick = (c.thicknessDp * dp).coerceIn(1f, d / 2f)
        val oval = RectF(cx - d / 2f + thick / 2f, cy - d / 2f + thick / 2f, cx + d / 2f - thick / 2f, cy + d / 2f - thick / 2f)
        val squareBox = RectF(cx - d / 2f, cy - d / 2f, cx + d / 2f, cy + d / 2f)
        val cap = if (c.roundCaps) Paint.Cap.ROUND else Paint.Cap.BUTT
        val start = c.arcStartDeg
        val sweep = c.arcSweepDeg.coerceIn(1f, 360f)

        if (c.showTrack) {
            val track = Paint(Paint.ANTI_ALIAS_FLAG)
            track.style = Paint.Style.STROKE
            track.strokeWidth = thick
            track.strokeCap = cap
            track.color = DynamicColors.resolve(context, c.trackColor, dark)
            canvas.drawArc(oval, start, sweep, false, track)
        }

        val filled = sweep * progress
        if (filled <= 0.2f) return
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        fill.style = Paint.Style.STROKE
        fill.strokeWidth = thick
        fill.strokeCap = cap
        // Sweep gradients start at 3 o'clock; rotate so the first colour sits at the start of the arc.
        applyFill(fill, context, c, color, squareBox, dark, sweepFraction = filled / 360f, sweepRotationDeg = start)
        applyShadow(fill, context, c, dp, dark)
        canvas.drawArc(oval, start, filled, false, fill)
    }

    // ───────────────────────────── text ─────────────────────────────

    /** One run of text with its own style (see [parseRich]). */
    private class Seg(val text: String, val bold: Boolean, val italic: Boolean, val light: Boolean, val color: Int?)

    private val TAG = Regex("<(/?)(b|i|l|c)(?:=#?([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8}))?>")

    /**
     * Mixed styles in one text. Tags: `<b>bold</b>`, `<i>italic</i>`, `<l>light</l>`,
     * `<c=FF8800>colour</c>` (RRGGBB or AARRGGBB). Text without tags is a single run.
     */
    private fun parseRich(s: String): List<Seg> {
        val out = ArrayList<Seg>()
        var bold = false
        var italic = false
        var light = false
        val colors = ArrayList<Int>()
        var last = 0
        for (m in TAG.findAll(s)) {
            if (m.range.first > last) {
                out.add(Seg(s.substring(last, m.range.first), bold, italic, light, colors.lastOrNull()))
            }
            val closing = m.groupValues[1] == "/"
            when (m.groupValues[2]) {
                "b" -> bold = !closing
                "i" -> italic = !closing
                "l" -> light = !closing
                "c" -> if (closing) {
                    if (colors.isNotEmpty()) colors.removeAt(colors.lastIndex)
                } else {
                    val hex = m.groupValues[3]
                    if (hex.isNotEmpty()) {
                        val v = hex.toLong(16).toInt()
                        colors.add(if (hex.length == 6) (0xFF000000.toInt() or v) else v)
                    }
                }
            }
            last = m.range.last + 1
        }
        if (last < s.length) out.add(Seg(s.substring(last), bold, italic, light, colors.lastOrNull()))
        return out
    }

    /** Live values you can put inside a custom text, e.g. `<b>{hh}</b>:<l>{mm}</l>`. */
    private fun expandTokens(s: String, c: WidgetComponent, now: Long, batteryPercent: Int): String {
        if (!s.contains('{')) return s
        val batt = if (batteryPercent < 0) "--" else batteryPercent.toString()
        return s
            .replace("{time}", format(if (c.use24h) "HH:mm" else "h:mm", now))
            .replace("{hh}", format(if (c.use24h) "HH" else "h", now))
            .replace("{mm}", format("mm", now))
            .replace("{ampm}", format("a", now))
            .replace("{date}", format(c.format.ifBlank { "EEE, d MMM" }, now))
            .replace("{weekday}", format("EEEE", now))
            .replace("{day}", format("d", now))
            .replace("{month}", format("MMM", now))
            .replace("{battery}", "$batt%")
            .replace("{level}", batt)
    }

    private fun drawText(
        canvas: Canvas, context: Context, c: WidgetComponent, color: Int, box: RectF,
        dp: Float, dark: Boolean, now: Long, batteryPercent: Int
    ) {
        val bx = box.left
        val by = box.top
        val bw = box.width()
        val bh = box.height()

        var text = when (c.type) {
            ComponentType.TIME -> format(if (c.use24h) "HH:mm" else "h:mm", now)
            ComponentType.AMPM -> format("a", now)
            ComponentType.DATE -> format(c.format.ifBlank { "EEE, d MMM" }, now)
            ComponentType.WEEKDAY -> format(c.format.ifBlank { "EEEE" }, now)
            ComponentType.BATTERY -> batteryLabel(context, batteryPercent)
            ComponentType.TEXT -> expandTokens(c.text, c, now, batteryPercent)
            else -> ""
        }
        if (c.allCaps) text = text.uppercase()
        if (text.isEmpty()) return

        val segs: List<Seg> = if (c.type == ComponentType.TEXT) parseRich(text) else listOf(Seg(text, false, false, false, null))
        if (segs.isEmpty()) return

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.letterSpacing = c.letterSpacing

        fun setFace(s: Seg) {
            paint.typeface = typeface(context, c, c.bold || s.bold, c.italic || s.italic, s.light)
        }

        fun widthOf(size: Float, sampleDigits: Boolean): Float {
            paint.textSize = size
            var sum = 0f
            for (s in segs) {
                setFace(s)
                sum += paint.measureText(if (sampleDigits) s.text.replace(Regex("[0-9]"), "0") else s.text)
            }
            return sum
        }

        // Fit to the box. A fixed sample is measured for time / AM-PM / live tokens so the size doesn't jump every minute.
        val base = bh * 0.8f
        val sampleWidth = when {
            c.type == ComponentType.TIME -> { setFace(segs[0]); paint.textSize = base; paint.measureText("00:00") }
            c.type == ComponentType.AMPM -> { setFace(segs[0]); paint.textSize = base; paint.measureText("MM") }
            c.type == ComponentType.TEXT && c.text.contains('{') -> widthOf(base, true)
            else -> widthOf(base, false)
        }
        val fit = if (sampleWidth > bw && sampleWidth > 0f) base * bw / sampleWidth else base
        val size = (fit * c.textScale.coerceIn(0.3f, 1f)).coerceAtLeast(1f)

        val tw = widthOf(size, false)
        val startX = when (c.align) {
            TextAlignment.START -> bx
            TextAlignment.CENTER -> bx + (bw - tw) / 2f
            TextAlignment.END -> bx + bw - tw
        }
        setFace(segs[0])
        paint.textSize = size
        val fm = paint.fontMetrics
        val baseline = by + bh / 2f - (fm.ascent + fm.descent) / 2f
        val textBounds = RectF(startX, baseline + fm.ascent, startX + tw, baseline + fm.descent)

        val hasOutline = c.outline.enabled && c.outline.widthDp > 0f

        // Pass 1: outline (drawn first so it sits behind the letters). The shadow comes from this pass when there is one.
        if (hasOutline) {
            paint.style = Paint.Style.STROKE
            paint.strokeJoin = Paint.Join.ROUND
            // a stroke is centred on the glyph edge, so double it to get the chosen width outside the letters
            paint.strokeWidth = c.outline.widthDp * dp * 2f
            paint.shader = null
            paint.color = DynamicColors.resolve(context, c.outline.color, dark)
            applyShadow(paint, context, c, dp, dark)
            var x = startX
            for (s in segs) {
                setFace(s)
                paint.textSize = size
                canvas.drawText(s.text, x, baseline, paint)
                x += paint.measureText(s.text)
            }
        }

        // Pass 2: the letters themselves
        paint.style = Paint.Style.FILL
        paint.strokeWidth = 0f
        if (hasOutline) paint.clearShadowLayer() else applyShadow(paint, context, c, dp, dark)
        var x = startX
        for (s in segs) {
            setFace(s)
            paint.textSize = size
            if (s.color != null) {
                // an inline <c=...> colour wins over the gradient
                paint.shader = null
                paint.color = Color.argb(
                    (Color.alpha(s.color) * c.color.alpha.coerceIn(0f, 1f)).toInt().coerceIn(0, 255),
                    Color.red(s.color), Color.green(s.color), Color.blue(s.color)
                )
            } else {
                applyFill(paint, context, c, color, textBounds, dark)
            }
            canvas.drawText(s.text, x, baseline, paint)
            x += paint.measureText(s.text)
        }
    }

    // ───────────────────────────── images ─────────────────────────────

    private fun drawImage(
        canvas: Canvas, context: Context, c: WidgetComponent, color: Int,
        bx: Float, by: Float, bw: Float, bh: Float, dp: Float, placeholders: Boolean
    ) {
        val bmp = if (c.image.isNotBlank()) WidgetAssets.bitmap(context, c.image) else null
        val box = RectF(bx, by, bx + bw, by + bh)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        if (bmp == null) {
            if (placeholders) { // editor only: show where an empty / missing image sits
                val r = (c.cornerDp * dp).coerceAtMost(min(bw, bh) / 2f)
                paint.color = 0x33FFFFFF
                canvas.drawRoundRect(box, r, r, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.5f * dp
                paint.color = 0x99FFFFFF.toInt()
                canvas.drawRoundRect(box, r, r, paint)
                paint.style = Paint.Style.FILL
                paint.textSize = min(bh * 0.3f, 14f * dp)
                val label = if (c.image.isBlank()) "Image" else "Missing"
                canvas.drawText(label, bx + (bw - paint.measureText(label)) / 2f, by + bh / 2f + paint.textSize / 3f, paint)
            }
            return
        }

        val bw0 = bmp.width.toFloat()
        val bh0 = bmp.height.toFloat()
        val src: RectF
        val dest: RectF
        when (c.imageFit) {
            ImageFit.STRETCH -> { src = RectF(0f, 0f, bw0, bh0); dest = box }
            ImageFit.FIT -> {
                val s = min(bw / bw0, bh / bh0)
                val dw = bw0 * s
                val dh = bh0 * s
                src = RectF(0f, 0f, bw0, bh0)
                dest = RectF(bx + (bw - dw) / 2f, by + (bh - dh) / 2f, bx + (bw + dw) / 2f, by + (bh + dh) / 2f)
            }
            ImageFit.FILL -> {
                val s = max(bw / bw0, bh / bh0)
                val cw = bw / s
                val ch = bh / s
                src = RectF((bw0 - cw) / 2f, (bh0 - ch) / 2f, (bw0 + cw) / 2f, (bh0 + ch) / 2f)
                dest = box
            }
        }

        val shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        shader.setLocalMatrix(Matrix().apply { setRectToRect(src, dest, Matrix.ScaleToFit.FILL) })
        paint.isFilterBitmap = true
        paint.shader = shader
        if (c.tintImage) {
            paint.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
        } else {
            paint.alpha = Color.alpha(color)
        }
        val r = (c.cornerDp * dp).coerceAtMost(min(dest.width(), dest.height()) / 2f)
        canvas.drawRoundRect(dest, r, r, paint)
    }

    // ───────────────────────────── helpers ─────────────────────────────

    private fun format(pattern: String, now: Long): String = try {
        SimpleDateFormat(pattern, Locale.getDefault()).format(Date(now))
    } catch (_: IllegalArgumentException) {
        "?"
    }

    private var lastCharging = false

    /** Battery percent 0..100, or -1 when it can't be read. Also remembers the charging state for [batteryLabel]. */
    private fun batteryLevel(context: Context): Int {
        val i = context.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return -1
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        lastCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        return if (level >= 0 && scale > 0) level * 100 / scale else -1
    }

    private fun batteryLabel(context: Context, percent: Int): String {
        if (percent < 0) return "--%"
        return (if (lastCharging) "⚡ " else "") + "$percent%"
    }
}
