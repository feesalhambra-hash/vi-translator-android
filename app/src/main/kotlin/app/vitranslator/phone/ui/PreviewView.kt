package app.vitranslator.phone.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import app.vitranslator.phone.PillBorder
import app.vitranslator.phone.Prefs
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The game picture (16:9), as the desktop's preview, with the latest translation of each area where
 * it would show. In the Read areas tab ([editAreas]) the areas are drawn over it too: each read area
 * as a dashed box in the accent colour, and the region its translation goes in as a blue dashed box
 * (the selected ones with their corner handles, the selected region with its "Translation · name"
 * tag). While the profile in use can be changed, an area or its translation region moves when
 * dragged and resizes from its corner (stored as fractions of the picture); a translation region
 * dragged from a preset place becomes a custom one at the same spot, as on the desktop.
 */
@SuppressLint("ViewConstructor")
class PreviewView(private val k: Kit, private val cfg: Cfg) : View(k.ctx) {
    /** the border around the translation pills, as the user chose it (nothing when it's off) */
    var pillBorderColor: Int = Prefs(k.ctx).pillBorder
        set(v) {
            field = v
            invalidate()
        }

    data class TranslationLabel(
        val text: String,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        /** a spoken line (a subtitle or a dialogue line), not a menu or a sign */
        val subtitle: Boolean = false,
    )

    var picture: Bitmap? = null
        set(v) {
            field = v
            invalidate()
        }

    /** the latest translation of each area (area id -> text) */
    var shown: Map<String, String> = emptyMap()
        set(v) {
            field = v
            invalidate()
        }

    /** the sample text shown in every area when there is no translation (Show sample text) */
    var sample: String? = null
        set(v) {
            field = v
            invalidate()
        }

    var selected: String? = null
        set(v) {
            field = v
            invalidate()
        }

    var rtl = true

    /** the Read areas tab: the read areas and translation regions drawn, and dragged (off in Play) */
    var editAreas = false
        set(v) {
            field = v
            invalidate()
        }

    /** draw the translations (off when the core's TV page draws them over this) */
    var drawText = true
    var translationLabels: List<TranslationLabel> = emptyList()
        set(v) {
            field = v
            invalidate()
        }
    var drawTranslationLabels = false

    /** How to fill a pill: [Prefs.PILL_DARK], [Prefs.PILL_CLEAR], or [Prefs.PILL_AUTO]. */
    var pillFill = Prefs.PILL_DARK
        set(v) {
            field = v
            invalidate()
        }

    /** How solid the dark pill is, in percent. */
    var pillOpacity = 85
        set(v) {
            field = v
            invalidate()
        }

    /** Source image ratio, used to map labels through the preview's center crop or letterboxing. */
    var translationAspectRatio = 0f
        set(v) {
            field = v
            invalidate()
        }
    var translationFillCenter = false
        set(v) {
            field = v
            invalidate()
        }
    /** The labels' fractions are of the whole view: a stream's video, stretched to fill it. */
    var translationStretch = false
        set(v) {
            field = v
            invalidate()
        }
    var fps: String? = null

    /** an area was moved or resized (by a drag) */
    var moved: ((JSONObject) -> Unit)? = null

    /** a translation region dragged from its preset place became a custom one */
    var madeCustom: ((JSONObject) -> Unit)? = null

    /** an area was tapped */
    var tapped: ((String) -> Unit)? = null

    private val frame = RectF()
    private val box = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = k.dp(1.5f).toFloat()
        color = k.accent
        pathEffect = DashPathEffect(floatArrayOf(k.dp(5).toFloat(), k.dp(4).toFloat()), 0f)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = k.dp(10).toFloat()
        typeface = k.bold
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val bandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = BLUE
        pathEffect = DashPathEffect(floatArrayOf(k.dp(5).toFloat(), k.dp(4).toFloat()), 0f)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        // (16:9 inside the room there is: full screen on a phone wider than 16:9, the height sets the
        // size and the sides stay black, instead of the picture's top and bottom cut off)
        val room = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(heightMeasureSpec)
        if (w * 9 / 16 > room) setMeasuredDimension(room * 16 / 9, room)
        else setMeasuredDimension(w, w * 9 / 16)
    }

    /** a video surface under this view ([app.vitranslator.phone.ps.VideoOut]): see-through while the stream draws there */
    var overVideo = false

    /** A live camera surface under this view: draw only the reading/translation overlays. */
    var transparent = false
        set(v) {
            field = v
            invalidate()
        }

    /** told when the video under this view starts or stops showing */
    var videoChanged: ((Boolean) -> Unit)? = null
    private var lastVideo = false

    override fun onDraw(c: Canvas) {
        frame.set(0f, 0f, width.toFloat(), height.toFloat())
        val video = overVideo && app.vitranslator.phone.ps.VideoOut.drawing
        if (video != lastVideo) {
            lastVideo = video
            videoChanged?.let { f -> post { f(video) } }
        }
        if (!video && !transparent) {
            c.drawColor(k.stage)
            picture?.let { c.drawBitmap(it, null, frame, fill) }
        }
        // (looked at again soon: the video starts or stops without a new picture to redraw this)
        if (overVideo) postInvalidateDelayed(VIDEO_CHECK_MS)
        val areas = cfg.areas()
        val style = cfg.style()
        val edit = !cfg.locked()
        for (i in 0 until areas.length()) {
            val a = areas.optJSONObject(i) ?: continue
            // (a part of the game the app reads by itself, GTA VI's help box: no region to show or edit)
            if (a.optBoolean("unlisted")) continue
            val r = rectOf(a)
            val sel = a.optString("id") == selected
            val on = a.optBoolean("enabled", true)
            val band = bandOf(a)
            // the region the translation goes in (blue), then the read area (yellow) over it
            if (editAreas && on) {
                bandPaint.strokeWidth = k.dp(if (sel) 2f else 1.5f).toFloat()
                bandPaint.alpha = if (sel) 255 else 115
                if (sel) {
                    fill.color = BLUE
                    fill.alpha = 15
                    c.drawRect(band, fill)
                    fill.alpha = 255
                }
                c.drawRect(band, bandPaint)
            }
            if (editAreas) {
                box.alpha = if (on) 255 else 90
                box.strokeWidth = k.dp(if (sel) 2.2f else 1.4f).toFloat()
                c.drawRect(r, box)
                // its name, in a little tab above the box
                labelPaint.color = k.accent
                c.drawText(a.optString("name"), r.left + k.dp(3), max(r.top - k.dp(4), labelPaint.textSize), labelPaint)
                if (sel && edit) {
                    fill.color = k.accent
                    c.drawCircle(r.right, r.bottom, k.dp(7).toFloat(), fill)
                }
            }
            val t = (if (drawText) shown[a.optString("id")] else null) ?: sample
            if (!t.isNullOrEmpty() && on) drawText(c, t, a, Cfg.styleOf(a, style), band)
            if (editAreas && on && sel) {
                tag(c, T("Translation · {name}", "name" to a.optString("name")), band)
                if (edit) {
                    fill.color = BLUE
                    c.drawCircle(band.right, band.bottom, k.dp(7).toFloat(), fill)
                }
            }
        }
        if (drawTranslationLabels && translationLabels.isNotEmpty()) {
            drawTranslationLabels(c)
        }
        fps?.let {
            labelPaint.color = k.neon
            c.drawText(it, width - labelPaint.measureText(it) - k.dp(8), k.dp(16).toFloat(), labelPaint)
        }
    }

    private fun drawTranslationLabels(c: Canvas) {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            typeface = if (rtl) k.font("Tajawal-Bold.ttf") else k.bold
        }
        val horizontalPad = k.dp(8).toFloat()
        val maxVerticalPad = k.dp(4).toFloat()
        val corner = k.dp(7).toFloat()
        val background = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = PillBorder.fill(pillOpacity)
        }
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pillBorderColor
            style = Paint.Style.STROKE
            strokeWidth = k.dp(1).toFloat()
        }
        val drawBorder = Color.alpha(pillBorderColor) != 0
        val content = RectF(0f, 0f, width.toFloat(), height.toFloat())
        val aspect = translationAspectRatio
        if (aspect > 0f && width > 0 && height > 0 && !translationStretch) {
            if (translationFillCenter) {
                if (width.toFloat() / height > aspect) {
                    content.top = (height - width / aspect) / 2f
                    content.bottom = content.top + width / aspect
                } else {
                    content.left = (width - height * aspect) / 2f
                    content.right = content.left + height * aspect
                }
            } else {
                if (width.toFloat() / height > aspect) {
                    content.right = height * aspect
                    content.left = (width - content.right) / 2f
                } else {
                    content.bottom = width / aspect
                    content.top = (height - content.bottom) / 2f
                }
            }
        }
        c.save()
        c.clipRect(0f, 0f, width.toFloat(), height.toFloat())
        for (label in translationLabels) {
            if (label.text.isBlank()) continue
            val anchor = RectF(
                content.left + label.left * content.width(),
                content.top + label.top * content.height(),
                content.left + label.right * content.width(),
                content.top + label.bottom * content.height(),
            )
            if (anchor.width() <= 0f || anchor.height() <= 0f) continue
            // the pill is the line's own box, as the game drew it: it covers the English it replaces,
            // and no wider than that line
            val boxWidth = minOf(anchor.width(), width.toFloat())
            val left = anchor.centerX().let { (it - boxWidth / 2f).coerceIn(0f, (width - boxWidth).coerceAtLeast(0f)) }
            val sidePad = minOf(horizontalPad, boxWidth * 0.05f)
            val verticalPad = minOf(maxVerticalPad, anchor.height() * 0.1f)
            val textWidth = (boxWidth - 2 * sidePad).coerceAtLeast(1f).toInt()
            val availableTextHeight = (anchor.height() - 2 * verticalPad).coerceAtLeast(1f)
            // the line's own height sets the size, in steps: the few pixels a box rises or falls
            // between two reads must not resize the text, which reads as the pill breathing
            // (the line's box carries its leading: set a little under it, the text reads the size of
            // the English the pill covers instead of a size taller than it)
            val sizeStep = max(2f, height * 0.006f)
            val lineSize = ((anchor.height() * TEXT_OF_LINE / sizeStep).roundToInt() * sizeStep)
                .coerceAtLeast(1f)
            val smallest = lineSize * 0.6f
            paint.textSize = lineSize
            fun makeLayout(w: Int) =
                StaticLayout.Builder.obtain(label.text, 0, label.text.length, paint, w)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setTextDirection(if (rtl) TextDirectionHeuristics.RTL else TextDirectionHeuristics.LTR)
                    .build()
            var attempt = 0
            var layout = makeLayout(textWidth)
            // a translation that does not fit the line shrinks a little, then takes the extra height
            // rather than growing sideways into the neighbours' lines
            while (layout.height > availableTextHeight && paint.textSize > smallest && attempt < 3) {
                paint.textSize = (paint.textSize * 0.85f).coerceAtLeast(smallest)
                layout = makeLayout(textWidth)
                attempt++
            }
            val boxHeight = max(anchor.height(), layout.height + 2 * verticalPad)
            val top = (anchor.centerY() - boxHeight / 2f).coerceIn(0f, (height - boxHeight).coerceAtLeast(0f))
            val clear = when (pillFill) {
                Prefs.PILL_CLEAR -> true
                Prefs.PILL_AUTO -> !label.subtitle
                else -> false
            }
            if (!clear) c.drawRoundRect(left, top, left + boxWidth, top + boxHeight, corner, corner, background)
            val borderInset = if (drawBorder) border.strokeWidth / 2f else 0f
            if (drawBorder) {
                c.drawRoundRect(
                    left + borderInset,
                    top + borderInset,
                    left + boxWidth - borderInset,
                    top + boxHeight - borderInset,
                    corner,
                    corner,
                    border,
                )
            }
            c.save()
            c.translate(left + sidePad, top + (boxHeight - layout.height) / 2f)
            if (clear) {
                // (no box to read against: the text carries its own dark edge instead)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = max(2f, paint.textSize * 0.09f)
                paint.color = Color.argb(204, 0, 0, 0)
                layout.draw(c)
                paint.style = Paint.Style.FILL
                paint.color = Color.WHITE
            }
            layout.draw(c)
            c.restore()
        }
        c.restore()
    }

    /** The translation in the area's text style, scaled from 1080p to this preview, placed in its region. */
    private fun drawText(c: Canvas, s: String, a: JSONObject, st: JSONObject, out: RectF) {
        val scale = height / 1080f
        textPaint.textSize = (st.optDouble("font_size", 26.0) * a.optDouble("font_scale", 1.0) * scale).toFloat().coerceAtLeast(k.dp(7).toFloat())
        textPaint.typeface = fontFor(a.optString("font_family").ifEmpty { st.optString("font_family") }, st.optBoolean("bold"))
        textPaint.color = Kit.parse(st.optString("text_color", "#ffffff"))
        val pad = (st.optDouble("padding", 10.0) * scale).toFloat()
        val (valign, halign) = alignOf(a.optString("placement"), a)
        val most = max(out.width() - 2 * pad, k.dp(20).toFloat()).toInt()
        val lw = layout(s, most, st).let { l -> (0 until l.lineCount).maxOf { l.getLineWidth(it) } }
        // (laid out again as wide as its longest line: the box then hugs the text, its lines centred)
        val layout = layout(s, kotlin.math.ceil(lw).toInt().coerceIn(1, most), st)
        val h = layout.height
        val top = when (valign) {
            "top" -> out.top
            "middle" -> out.centerY() - h / 2f - pad
            else -> out.bottom - h - 2 * pad
        }
        val left = when (halign) {
            "left" -> out.left
            "right" -> out.right - layout.width - 2 * pad
            else -> out.centerX() - layout.width / 2f - pad
        }
        val bg = a.optString("background")
        if (bg != "none") {
            val alpha = if (bg == "game") 0.7 else st.optDouble("bg_opacity", 0.65)
            fill.color = Kit.parse(st.optString("bg_color", "#000000"))
            fill.alpha = (alpha * 255).toInt().coerceIn(0, 255)
            val r = (st.optDouble("radius", 10.0) * scale).toFloat()
            c.drawRoundRect(left, top, left + layout.width + 2 * pad, top + h + 2 * pad, r, r, fill)
            fill.alpha = 255
        }
        c.save()
        c.translate(left + pad, top + pad)
        val ow = st.optDouble("outline_width", 0.0).toFloat() * scale
        if (ow > 0f || bg == "none") {
            textPaint.style = Paint.Style.STROKE
            textPaint.strokeWidth = max(ow * 2, if (bg == "none") 2f * scale + 1f else 0f)
            val col = textPaint.color
            textPaint.color = Kit.parse(st.optString("outline_color", "#000000"))
            layout.draw(c)
            textPaint.color = col
            textPaint.style = Paint.Style.FILL
        }
        layout.draw(c)
        c.restore()
    }

    private fun layout(s: String, w: Int, st: JSONObject) = StaticLayout.Builder.obtain(s, 0, s.length, textPaint, w)
        .setAlignment(Layout.Alignment.ALIGN_CENTER)
        .setLineSpacing(0f, st.optDouble("line_height", 1.5).toFloat().coerceIn(1f, 2.2f) * 0.8f)
        .setTextDirection(if (rtl) android.text.TextDirectionHeuristics.RTL else android.text.TextDirectionHeuristics.LTR)
        .build()

    /** The selected region's tag, in a little blue tab over its top right corner. */
    private fun tag(c: Canvas, s: String, band: RectF) {
        val p = k.dp(5).toFloat()
        val w = labelPaint.measureText(s) + 2 * p
        val h = labelPaint.textSize + 2 * p
        val right = band.right.coerceIn(w, width.toFloat())
        val top = (band.top - h).coerceAtLeast(0f)
        fill.color = BLUE
        c.drawRoundRect(right - w, top, right, top + h, p, p, fill)
        labelPaint.color = 0xff04121c.toInt()
        c.drawText(s, right - w + p, top + p + labelPaint.textSize * 0.85f, labelPaint)
    }

    private fun fontFor(name: String, bold: Boolean) = when {
        name.startsWith("Lalezar") -> k.font("Lalezar-Regular.ttf")
        name.startsWith("Changa") -> k.font("Changa.ttf")
        name.startsWith("Cairo") -> k.font("Cairo.ttf")
        name.startsWith("Noto Sans Arabic") -> k.font("NotoSansArabic.ttf")
        // (Tajawal, and any font the phone doesn't have: Arabic needs one that has it)
        else -> k.font(if (bold) "Tajawal-Bold.ttf" else "Tajawal-Regular.ttf")
    }

    fun rectOf(a: JSONObject) = RectF(
        (a.optDouble("x") * width).toFloat(), (a.optDouble("y") * height).toFloat(),
        ((a.optDouble("x") + a.optDouble("w")) * width).toFloat(), ((a.optDouble("y") + a.optDouble("h")) * height).toFloat(),
    )

    /** Where the area's translation goes, in this view's pixels. */
    fun bandOf(a: JSONObject) = rectFor(a.optString("placement"), rectOf(a), width.toFloat(), height.toFloat(), a)

    // ---- dragging an area or its translation region (move), or its corner (resize)
    private var drag: JSONObject? = null
    private var resizing = false
    /** the translation region is dragged (not the read area) */
    private var dragBand = false
    /** the finger has moved far enough to be a drag, not a tap */
    private var dragging = false
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        // (Play's picture: nothing to drag, taps go to what holds it)
        if (!editAreas) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                lastX = e.x
                lastY = e.y
                drag = null
                dragging = false
                val areas = (0 until cfg.areas().length()).map { cfg.areas().getJSONObject(it) }.filter { !it.optBoolean("unlisted") }
                val handle = k.dp(22)
                fun near(x: Float, y: Float) = Math.hypot((e.x - x).toDouble(), (e.y - y).toDouble()) < handle
                // the selected area's corners first (the read area's, then its region's), then the
                // read area under the finger (the smallest), then a translation region
                val sel = areas.firstOrNull { it.optString("id") == selected }
                if (sel != null && !cfg.locked()) {
                    val r = rectOf(sel)
                    val band = bandOf(sel)
                    when {
                        near(r.right, r.bottom) -> { drag = sel; resizing = true; dragBand = false }
                        sel.optBoolean("enabled", true) && near(band.right, band.bottom) -> { drag = sel; resizing = true; dragBand = true }
                    }
                }
                if (drag == null) {
                    resizing = false
                    drag = areas.filter { rectOf(it).contains(e.x, e.y) }.minByOrNull { it.optDouble("w") * it.optDouble("h") }
                    dragBand = false
                    if (drag == null) {
                        // (the selected one's region first, as it is drawn on top)
                        drag = areas.filter { it.optBoolean("enabled", true) && bandOf(it).contains(e.x, e.y) }
                            .sortedWith(compareBy({ if (it === sel) 0 else 1 }, { bandOf(it).width() * bandOf(it).height() }))
                            .firstOrNull()
                        dragBand = drag != null
                    }
                }
                if (drag != null) parent?.requestDisallowInterceptTouchEvent(true)
                return drag != null
            }
            MotionEvent.ACTION_MOVE -> {
                val a = drag ?: return false
                if (cfg.locked() || a.optString("id") != selected) return true
                if (!dragging) {
                    // (a plain tap only selects; a region turns into a custom one when it's dragged)
                    if (Math.hypot((e.x - downX).toDouble(), (e.y - downY).toDouble()) < k.dp(6)) return true
                    dragging = true
                    if (dragBand && a.optString("placement") != "custom") {
                        toCustom(a)
                        madeCustom?.invoke(a)
                    }
                }
                val dx = (e.x - lastX) / width
                val dy = (e.y - lastY) / height
                lastX = e.x
                lastY = e.y
                val (kx, ky, kw, kh) = if (dragBand) listOf("out_x", "out_y", "out_w", "out_h") else listOf("x", "y", "w", "h")
                if (resizing) {
                    a.put(kw, round((a.optDouble(kw) + dx).coerceIn(0.02, 1 - a.optDouble(kx))))
                    a.put(kh, round((a.optDouble(kh) + dy).coerceIn(0.02, 1 - a.optDouble(ky))))
                } else {
                    a.put(kx, round((a.optDouble(kx) + dx).coerceIn(0.0, 1 - a.optDouble(kw))))
                    a.put(ky, round((a.optDouble(ky) + dy).coerceIn(0.0, 1 - a.optDouble(kh))))
                }
                invalidate()
                moved?.invoke(a)
                return true
            }
            MotionEvent.ACTION_UP -> {
                val a = drag
                drag = null
                if (a != null && !dragging) {
                    selected = a.optString("id")
                    tapped?.invoke(a.optString("id"))
                }
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    private fun round(v: Double) = Math.round(v * 10000) / 10000.0

    companion object {
        /** the translation regions' blue, to tell them apart from the yellow read areas */
        const val BLUE = 0xff00a8ff.toInt()

        /** how often a preview over a video surface looks whether the video started or stopped */
        const val VIDEO_CHECK_MS = 400L

        /** how much of a line's box the pill's text takes: the rest is the line's leading */
        const val TEXT_OF_LINE = 0.82f

        /**
         * Where the translation is drawn for an area (the desktop's common.js rectFor, the same
         * formula as the overlay's): [r] is the read area in pixels of a [cw] x [ch] picture.
         */
        fun rectFor(placement: String, r: RectF, cw: Float, ch: Float, a: JSONObject): RectF {
            fun clamp(v: Float, lo: Float, hi: Float) = v.coerceAtMost(hi).coerceAtLeast(lo)
            if (placement == "custom") {
                val w = (a.optDouble("out_w", 0.3) * cw).toFloat().coerceAtLeast(20f).coerceAtMost(cw)
                val h = (a.optDouble("out_h", 0.2) * ch).toFloat().coerceAtLeast(20f).coerceAtMost(ch)
                val x = clamp((a.optDouble("out_x") * cw).toFloat(), 0f, cw - w)
                val y = clamp((a.optDouble("out_y") * ch).toFloat(), 0f, ch - h)
                return RectF(x, y, x + w, y + h)
            }
            if (placement == "under_text" || placement == "above_text") {
                val h = (r.height() + kotlin.math.floor(ch * 0.4f)).coerceAtMost(ch)
                val w = r.width().coerceAtLeast(50f).coerceAtMost(cw)
                val x = clamp(r.left, 0f, cw - w)
                val y = clamp(if (placement == "under_text") r.top else r.bottom - h, 0f, ch - h)
                return RectF(x, y, x + w, y + h)
            }
            val band = kotlin.math.floor(ch * 0.4f)
            val side = kotlin.math.floor(cw * 0.35f)
            var (x, y, w, h) = when (placement) {
                "below" -> listOf(r.left, r.bottom, r.width(), band)
                "right" -> listOf(r.right, r.top, side, band)
                "left" -> listOf(r.left - side, r.top, side, band)
                "over" -> listOf(r.left, r.bottom - band, r.width(), band)
                else -> listOf(r.left, r.top - band, r.width(), band)
            }
            w = w.coerceAtLeast(50f).coerceAtMost(cw)
            h = h.coerceAtLeast(50f).coerceAtMost(ch)
            x = clamp(x, 0f, cw - w)
            y = clamp(y, 0f, ch - h)
            return RectF(x, y, x + w, y + h)
        }

        /** Where the text sits in its region (the desktop's alignOf): vertical to horizontal. */
        fun alignOf(placement: String, a: JSONObject): Pair<String, String> {
            if (placement == "under_text") return "top" to "left"
            if (placement == "above_text") return "bottom" to "center"
            if (placement == "custom") return a.optString("out_valign").ifEmpty { "bottom" } to a.optString("out_halign").ifEmpty { "center" }
            val tp = a.optString("text_pos").split("-")
            if (tp.size == 2 && tp[0].isNotEmpty() && tp[1].isNotEmpty()) return tp[0] to tp[1]
            return (if (placement == "above" || placement == "over") "bottom" else "top") to
                when (placement) { "right" -> "left"; "left" -> "right"; else -> "center" }
        }

        /** A preset placement turned into a custom region at the same spot (the desktop's toCustom). */
        fun toCustom(a: JSONObject) {
            val placement = a.optString("placement")
            if (placement == "custom") return
            val cw = 1920f
            val ch = 1080f // (the fractions don't depend on the size used here)
            val px = RectF((a.optDouble("x") * cw).toFloat(), (a.optDouble("y") * ch).toFloat(),
                ((a.optDouble("x") + a.optDouble("w")) * cw).toFloat(), ((a.optDouble("y") + a.optDouble("h")) * ch).toFloat())
            val r = rectFor(placement, px, cw, ch, a)
            val (v, h) = alignOf(placement, a)
            fun rd(d: Float) = Math.round(d * 10000.0) / 10000.0
            a.put("out_x", rd(r.left / cw)).put("out_y", rd(r.top / ch)).put("out_w", rd(r.width() / cw)).put("out_h", rd(r.height() / ch))
                .put("out_valign", v).put("out_halign", h).put("placement", "custom")
        }
    }
}
