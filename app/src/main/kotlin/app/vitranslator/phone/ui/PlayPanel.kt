package app.vitranslator.phone.ui

import android.app.Dialog
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.graphics.RectF
import android.util.LruCache
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.vitranslator.phone.App
import app.vitranslator.phone.Prefs
import app.vitranslator.phone.R
import app.vitranslator.phone.core.Line
import app.vitranslator.phone.ps.Ps5
import app.vitranslator.phone.ps.VideoOut
import app.vitranslator.phone.ps.chiaki.Chiaki
import app.vitranslator.phone.read.RecognizedTextBlock
import app.vitranslator.phone.read.Reader
import app.vitranslator.phone.run.Live
import app.vitranslator.phone.run.LiveCameraTranslator
import app.vitranslator.phone.run.TranslateService
import app.vitranslator.phone.xbox.XboxActivity
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Home: the picture with the read areas and their translations, what is happening (ready or
 * translating, the picture source, the translator, the read areas), one big Start / Stop (the phone's
 * own step: it opens the selected picture source), the Overlays and Live translations switches, where the
 * translations show, and the live translations.
 */
class PlayPanel(h: Host) : Panel(h) {
    private val start: TextView
    private val startNote: TextView
    private val preview = PreviewView(k, cfg)
    val cameraPreview = androidx.camera.view.PreviewView(h.act).apply {
        scaleType = androidx.camera.view.PreviewView.ScaleType.FILL_CENTER
        // A SurfaceView can cover sibling overlays despite their view order. TextureView keeps
        // the translation pills and the Neon frame composited above the live camera preview.
        implementationMode = androidx.camera.view.PreviewView.ImplementationMode.COMPATIBLE
        visibility = View.GONE
    }
    private val readingFrame = NeonReadingFrameView(k)
    private var frameToggle: View? = null
    private val stageMsg: LinearLayout
    private val stats: TextView
    /** the stream line (stream_stats): the Remote Play stream's fps, decode time, losses, bitrate, picture and decoder */
    private val streamLine: TextView

    /** the stream's video as it plays ([app.vitranslator.phone.ps.VideoOut]), under the preview */
    private val video = android.view.SurfaceView(h.act)

    /** the stream running at the last refresh (its picture cleared when it stops) */
    private var wasRunning = false
    private val glance = k.column()
    private val statusDot = View(h.act)
    private val statusText = k.text("", k.base - 1f, k.text, k.bold).apply {
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val title = k.text("", k.base + 15f, k.text, k.heavy).apply { setLineSpacing(0f, 1f) }
    private val profileChip = k.text("", k.base - 1f, k.text, k.bold).apply {
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        maxWidth = k.dp(150)
    }
    /** where the translations are shown, each switched on or off at once (the desktop's Play "Show on" card) */
    private val outputs = k.column()
    private val liveSection = k.column()
    private var tvs: List<app.vitranslator.phone.core.Tv> = emptyList()
    private var ticks = 0
    private var allOffShown = false
    private val log = k.column()
    private val paused: TextView
    private var langs = App.core.languages()
    private data class CachedLineView(val root: View, val original: TextView, val translation: TextView)
    private data class CachedOverlayLabel(
        val text: String,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    )
    private val lineViews = LinkedHashMap<Long, CachedLineView>()
    private val overlayLabelCache = LruCache<String, CachedOverlayLabel>(128)
    private val overlayOcr = Executors.newSingleThreadExecutor { task ->
        Thread(task, "preview-overlay-ocr").apply { isDaemon = true }
    }
    @Volatile private var overlayOcrAt = 0L
    @Volatile private var overlayOcrGeneration = 0L
    @Volatile private var overlayBlocks: List<RecognizedTextBlock> = emptyList()
    @Volatile private var overlayImageWidth = 0
    @Volatile private var overlayImageHeight = 0
    private data class OverlayOcrFrame(val bitmap: Bitmap, val recycle: Boolean, val generation: Long)
    private val pendingOverlayOcr = AtomicReference<OverlayOcrFrame?>()
    private val overlayOcrRunning = AtomicBoolean(false)
    private val cameraTranslations = LruCache<String, String>(128)
    private val cameraTranslationsInFlight = ConcurrentHashMap.newKeySet<String>()
    private val cameraTranslationExecutor = Executors.newFixedThreadPool(3) { task ->
        Thread(task, "camera-overlay-translate").apply { isDaemon = true }
    }
    @Volatile private var cameraOverlayActive = false
    private var cameraOverlayBlocks = emptyList<RecognizedTextBlock>()
    private var cameraOverlayLabels = emptyList<PreviewView.TranslationLabel>()
    private var cameraOverlayAspectRatio = 0f
    private var cameraOverlayWidth = 0
    private var cameraOverlayHeight = 0

    /** lines older than this were cleared from the list (clear) */
    private var clearedAt = 0L

    /** the picture full screen, while open: its translations follow the preview's */
    private var full: PreviewView? = null

    /** the full screen picture's window, and whether turning the phone sideways opened it (turning it back closes it) */
    private var fullDialog: Dialog? = null
    private var fullByTurning = false

    /** the full screen picture's controls (close, snapshot, the state), while open */
    private var fullControls: View? = null
    private var fullStatus: TextView? = null
    private var fullDot: View? = null
    private var fullStats: TextView? = null

    init {
        val framePrefs = Prefs(h.act)
        readingFrame.setFractions(
            framePrefs.readingFrameX,
            framePrefs.readingFrameY,
            framePrefs.readingFrameW,
            framePrefs.readingFrameH,
        )
        readingFrame.visibility = if (framePrefs.readingFrameEnabled) View.VISIBLE else View.GONE
        readingFrame.changed = { frameX, frameY, w, h ->
            framePrefs.readingFrameX = frameX
            framePrefs.readingFrameY = frameY
            framePrefs.readingFrameW = w
            framePrefs.readingFrameH = h
            syncReadingFrame(frameX, frameY, w, h)
        }
        syncReadingFrame(
            framePrefs.readingFrameX,
            framePrefs.readingFrameY,
            framePrefs.readingFrameW,
            framePrefs.readingFrameH,
        )

        // ---- who we are, and the game profile in use (to its screen)
        val logo = android.widget.ImageView(h.act).apply {
            setImageResource(R.mipmap.ic_launcher)
            clipToOutline = true
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            background = k.round(Color.TRANSPARENT, 12)
            layoutParams = LinearLayout.LayoutParams(k.dp(40), k.dp(40))
        }
        profileChip.apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(k.tinted(R.drawable.ic_profile, k.text, 18), null, null, null)
            compoundDrawablePadding = k.dp(8)
            background = k.round(k.panel, 999, k.line)
            setPadding(k.dp(14), k.dp(10), k.dp(14), k.dp(10))
            gravity = Gravity.CENTER_VERTICAL
            isClickable = false
            contentDescription = T("Reading frame")
        }
        add(k.row(logo, k.grow(k.text("بلاي ترانس · PlayTrans", k.base + 4f, k.text, k.heavy)), profileChip, gap = 12).apply {
            setPadding(0, k.dp(10), 0, k.dp(2))
        })

        // ---- start / stop (added under the state, below)
        start = k.button(T("Start translating"), primary = true, icon = R.drawable.ic_play) { startOrStop() }.apply {
            textSize = k.base + 3f
            minHeight = k.dp(62)
        }
        startNote = k.muted("", small = true).apply {
            gravity = Gravity.CENTER
            setPadding(k.dp(8), k.dp(8), k.dp(8), 0)
        }

        // ---- the picture
        stageMsg = k.column().apply { gravity = Gravity.CENTER }
        stats = k.text("", k.base - 2f, Color.WHITE, k.bold).apply {
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
            setPadding(k.dp(8), k.dp(6), k.dp(8), k.dp(6))
        }
        streamLine = k.text("", k.base - 4f, Color.WHITE).apply {
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
            setBackgroundColor(0x66000000)
            setPadding(k.dp(6), k.dp(3), k.dp(6), k.dp(3))
            visibility = View.GONE
        }
        val buttons = k.row(
            k.iconButton(R.drawable.ic_camera, T("Translate the whole picture")) { snapshot() },
            k.iconButton(R.drawable.ic_fullscreen, T("Full screen")) { fullScreen() },
            k.iconButton(R.drawable.ic_areas, T("Reading frame")) { toggleReadingFrame() }.also { frameToggle = it }.apply {
                contentDescription = T("Reading frame")
            },
            gap = 8,
        )
        val stage = FrameLayout(h.act).apply {
            background = k.round(k.stage, 22, k.line)
            clipToOutline = true
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            // (the stream's video, under the preview: drawn there by the stream itself, every frame)
            addView(video, FrameLayout.LayoutParams(0, 0, Gravity.TOP or Gravity.START))
            addView(cameraPreview, FrameLayout.LayoutParams(-1, -1))
            addView(preview, FrameLayout.LayoutParams(-1, -2))
            addView(readingFrame, FrameLayout.LayoutParams(-1, -2))
            addView(stageMsg, FrameLayout.LayoutParams(-1, -1))
            addView(stats, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
            addView(streamLine, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(0, 0, k.dp(100), 0) })
            addView(buttons, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(k.dp(10), k.dp(10), k.dp(10), k.dp(10)) })
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = k.dp(12) }
        }
        preview.tapped = { id -> preview.selected = id }
        preview.elevation = k.dp(16).toFloat()
        preview.overVideo = true
        preview.videoChanged = { stageMessage() }
        pinOver(video, preview)
        showVideo(video) { fullDialog == null }
        add(stage)

        // ---- what is happening: the state, its title, then the source, the translator and the read areas
        statusDot.layoutParams = LinearLayout.LayoutParams(k.dp(8), k.dp(8))
        add(k.row(statusDot, statusText, gap = 8).apply {
            background = k.round(k.panel, 999, k.line)
            setPadding(k.dp(14), k.dp(8), k.dp(14), k.dp(8))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = k.dp(18) }
        })
        add(title.apply { setPadding(0, k.dp(10), 0, k.dp(6)) })
        add(glance)
        add(start.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = k.dp(14) } })
        add(startNote)

        // ---- the quick switches (the desktop header's): over the game, and the live translations
        val overlays = toggleCard(R.drawable.ic_show, T("Overlays"), cfg.bool("overlays_enabled", true)) {
            cfg.put("overlays_enabled", it)
            listTvs()
        }
        val live = toggleCard(R.drawable.ic_translator, T("Live translations"), cfg.bool("live_translations", true)) {
            cfg.put("live_translations", it)
            refresh()
        }
        val frame = toggleCard(R.drawable.ic_areas, T("Reading frame"), Prefs(h.act).readingFrameEnabled) {
            val prefs = Prefs(h.act)
            prefs.readingFrameEnabled = it
            readingFrame.visibility = if (it) View.VISIBLE else View.GONE
            syncReadingFrame(prefs.readingFrameX, prefs.readingFrameY, prefs.readingFrameW, prefs.readingFrameH)
            refreshFrameToggle()
        }
        add(LinearLayout(h.act).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(overlays, LinearLayout.LayoutParams(0, -1, 1f))
            addView(live, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = k.dp(12) })
            addView(frame, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = k.dp(12) })
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = k.dp(18) }
        })
        add(pillBorderSelector().apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = k.dp(10) }
        })
        add(outputs.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = k.dp(12) } })

        // ---- live translations
        paused = k.badge(T("Paused"))
        val head = k.row(
            View(h.act).apply {
                background = k.round(k.neon, 999)
                layoutParams = LinearLayout.LayoutParams(k.dp(7), k.dp(7))
            },
            k.label(T("Live translations")),
            paused,
            k.grow(View(h.act)),
            k.link(T("clear")) {
                clearedAt = App.core.lines(1).lastOrNull()?.id ?: 0L
                lines()
            },
            k.iconButton(R.drawable.ic_fullscreen, T("Live translations full screen")) { liveFullScreen() },
        )
        liveSection.addView(head)
        liveSection.addView(k.gap(6))
        liveSection.addView(log)
        liveSection.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = k.dp(12) }
        add(liveSection)
    }

    /** A quick switch as a card: its icon, its switch, its name, and whether it is on. */
    private fun toggleCard(icon: Int, name: String, on: Boolean, changed: (Boolean) -> Unit): View {
        val state = k.text(T(if (on) "Turned on" else "Turned off"), k.base - 1.5f, k.muted)
        lateinit var sw: SwitchRow
        sw = k.switch("", on, small = true) {
            state.text = T(if (it) "Turned on" else "Turned off")
            changed(it)
        }.apply { contentDescription = name }
        return k.column(
            k.row(k.iconChip(icon, k.accentUi, 40, 20), k.grow(View(h.act)), sw, gap = 8),
            k.text(name, k.base + 1f, k.text, k.heavy).apply { setPadding(0, k.dp(10), 0, 0) },
            state,
        ).apply {
            background = k.round(k.panel, 22, k.line)
            setPadding(k.dp(14), k.dp(14), k.dp(14), k.dp(14))
            isClickable = true
            setOnClickListener { sw.performClick() }
        }
    }

    private fun pillBorderSelector(): View {
        val prefs = Prefs(h.act)
        val options = listOf(
            "None/Transparent (بدون إطار)" to Color.TRANSPARENT,
            "Cyan-Blue (#38BDF8)" to Color.rgb(0x38, 0xBD, 0xF8),
            "Neon-Green (#A8E063)" to Color.rgb(0xA8, 0xE0, 0x63),
            "Gold (#FACC15)" to Color.rgb(0xFA, 0xCC, 0x15),
            "Translucent White (#66FFFFFF)" to 0x66FFFFFF,
        )
        val chips = ArrayList<Pair<View, Int>>()
        val strip = LinearLayout(h.act).apply {
            orientation = LinearLayout.HORIZONTAL
            for ((label, color) in options) {
                val selected = prefs.pillBorderColor == color
                val swatch = View(h.act).apply {
                    background = k.round(color, 999, k.line)
                    layoutParams = LinearLayout.LayoutParams(k.dp(12), k.dp(12))
                }
                val chip = k.row(swatch, k.text(label, k.base - 2f, k.text, k.bold), gap = 7).apply {
                    minimumHeight = k.dp(38)
                    setPadding(k.dp(12), k.dp(7), k.dp(12), k.dp(7))
                    background = k.round(k.panel2, 999, if (selected) k.accentUi else k.line, if (selected) 2 else 1)
                    contentDescription = label
                    isClickable = true
                }
                chips.add(chip to color)
                chip.setOnClickListener {
                    prefs.pillBorderColor = color
                    preview.pillBorderColor = color
                    full?.pillBorderColor = color
                    for ((option, optionColor) in chips) {
                        val on = optionColor == color
                        option.background = k.round(k.panel2, 999, if (on) k.accentUi else k.line, if (on) 2 else 1)
                    }
                }
                addView(chip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = k.dp(8) })
            }
        }
        return k.column(
            k.text(T("Pill Border Color (إطار البطاقات)"), k.base, k.text, k.bold),
            android.widget.HorizontalScrollView(h.act).apply {
                isHorizontalScrollBarEnabled = false
                addView(strip)
            },
        ).apply {
            background = k.round(k.panel, 16, k.line)
            setPadding(k.dp(12), k.dp(10), k.dp(12), k.dp(10))
        }
    }

    /** Send only the neon frame's rectangle to the OCR/translation core. */
    private fun syncReadingFrame(x: Float, y: Float, w: Float, height: Float) {
        val enabled = Prefs(h.act).readingFrameEnabled
        val validRegion = enabled &&
            x.isFinite() && y.isFinite() && w.isFinite() && height.isFinite() &&
            x >= 0f && y >= 0f && w > 0f && height > 0f &&
            x + w <= 1f && y + height <= 1f &&
            w * 640f >= 8f && height * 360f >= 8f
        val area = JSONObject()
            .put("id", "reading_frame")
            .put("name", "Reading frame")
            .put("enabled", true)
            .put("x", (if (validRegion) x else 0f).toDouble())
            .put("y", (if (validRegion) y else 0f).toDouble())
            .put("w", (if (validRegion) w else 1f).toDouble())
            .put("h", (if (validRegion) height else 1f).toDouble())
            .put("placement", "over")
            .put("font_scale", 1.0)
            .put("font_family", "")
            .put("background", "game")
        cfg.c.put("areas", JSONArray().put(area))
        cfg.put("device_overlays", true)
        val more = cfg.profileOpts().optJSONObject("more") ?: JSONObject().also { cfg.profileOpts().put("more", it) }
        more.put(Cfg.COVER, true)
        val style = cfg.style()
        style.put("bg_opacity", 0.96)
        cfg.touched("areas", "style", "profile_opts")
    }

    private fun toggleReadingFrame() {
        val prefs = Prefs(h.act)
        prefs.readingFrameEnabled = !prefs.readingFrameEnabled
        readingFrame.visibility = if (prefs.readingFrameEnabled) View.VISIBLE else View.GONE
        syncReadingFrame(
            prefs.readingFrameX,
            prefs.readingFrameY,
            prefs.readingFrameW,
            prefs.readingFrameH,
        )
        refreshFrameToggle()
    }

    private fun refreshFrameToggle() {
        val enabled = Prefs(h.act).readingFrameEnabled
        frameToggle?.let { button ->
            button.background = k.round(
                if (enabled) 0xAA00E5FF.toInt() else 0x66000000,
                999,
                if (enabled) 0xFF00E5FF.toInt() else 0x33FFFFFF,
                1,
            )
            button.alpha = if (enabled) 1f else 0.72f
        }
    }

    override fun refresh() {
        Prefs(h.act).stackedLines = false
        val framePrefs = Prefs(h.act)
        readingFrame.visibility = if (framePrefs.readingFrameEnabled) View.VISIBLE else View.GONE
        refreshFrameToggle()
        syncReadingFrame(framePrefs.readingFrameX, framePrefs.readingFrameY, framePrefs.readingFrameW, framePrefs.readingFrameH)
        langs = App.core.languages()
        val overlaysOnPhone = cfg.bool("device_overlays", true)
        preview.drawText = false
        preview.drawTranslationLabels = overlaysOnPhone
        if (!cameraOverlayActive) preview.pillBorderColor = Prefs(h.act).pillBorderColor
        val running = Live.state in listOf(Live.State.STARTING, Live.State.CONNECTING, Live.State.READING)
        val camera = Prefs(h.act).console == "camera"
        // (stopped: the picture goes — the stream's video surface kept its last frame on screen, frozen; hidden, its
        // surface goes with it, and a new one comes when it's shown again for the next stream)
        if (running != wasRunning) {
            wasRunning = running
            video.visibility = if (running && !camera) View.VISIBLE else View.INVISIBLE
            if (!running) {
                preview.picture = null
                preview.translationLabels = emptyList()
                full?.translationLabels = emptyList()
                overlayBlocks = emptyList()
                stageMessage()
            }
        }
        cameraPreview.visibility = if (camera && running && Prefs(h.act).preview) View.VISIBLE else View.GONE
        preview.transparent = camera && running && Prefs(h.act).preview
        preview.overVideo = !camera
        fullState()
        start.text = if (running) T("Stop") else T("Start translating")
        start.background = if (running) k.round(k.panel2, 999, k.muted, 1.5) else k.sunset(999)
        start.setTextColor(if (running) k.text else Color.WHITE)
        start.setCompoundDrawablesRelativeWithIntrinsicBounds(if (running) k.tinted(R.drawable.ic_stop, k.err, 20) else k.tinted(R.drawable.ic_play, Color.WHITE, 20), null, null, null)
        // (what is happening: the state in a few words, and the screen's title)
        val (st, color) = h.status()
        statusText.text = st
        statusText.setTextColor(if (Live.state == Live.State.FAILED) k.err else k.text)
        statusDot.background = k.round(color, 999)
        title.text = when (Live.state) {
            Live.State.READING -> T("Translating")
            Live.State.STARTING, Live.State.CONNECTING -> T("Starting…")
            else -> T("Ready to translate")
        }
        profileChip.text = T("Reading frame")
        val console = Prefs(h.act).console
        startNote.text = when {
            console == "xbox" && Prefs(h.act).xboxWebPlayer -> T("Xbox: Microsoft's Remote Play player opens; keep the phone's screen on while playing.")
            console == "xbox" -> T("Keep VI Translator open while playing (with an Xbox the screen can be off).")
            console == "ps5" -> T("Keep VI Translator open while playing (with a PS5 the screen can be off).")
            console == "card" -> T("Keep the capture card plugged into the phone while playing (the screen can be off).")
            console == "camera" -> T("Point your phone at any TV or monitor to translate its on-screen text live.")
            else -> T("Choose your console in Source first.")
        }
        val rtl = langs.firstOrNull { it.code == cfg.str("target_lang", "ar") }?.rtl ?: true
        preview.rtl = rtl
        stageMessage()
        glance()
        listTvs()
        paused.visibility = if (cfg.bool("live_translations", true)) View.GONE else View.VISIBLE
        liveSection.visibility = View.GONE
        lines()
    }

    private fun stageMessage() {
        stageMsg.removeAllViews()
        val on = Prefs(h.act).preview
        stageMsg.visibility = View.VISIBLE
        when {
            !on -> {
                stageMsg.addView(k.icon(R.drawable.ic_eye_off, k.muted, 28))
                stageMsg.addView(k.text(T("Preview is off"), k.base + 1f, Color.WHITE, k.bold).apply { gravity = Gravity.CENTER; setPadding(0, k.dp(6), 0, 0) })
                stageMsg.addView(k.text(T("Translations keep working. Turn it on to see the game here."), k.base - 1.5f, k.muted).apply { gravity = Gravity.CENTER })
                stageMsg.addView(k.button(T("Turn on preview")) {
                    Prefs(h.act).preview = true
                    h.rerender()
                }.apply { layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = k.dp(8) } })
                stageMsg.setBackgroundColor(k.stage)
            }
            preview.picture == null && !VideoOut.drawing && !(Prefs(h.act).console == "camera" && Live.state == Live.State.READING && Prefs(h.act).preview) -> {
                stageMsg.addView(k.text(T("No picture yet"), k.base + 1f, Color.WHITE, k.bold).apply { gravity = Gravity.CENTER })
                val detail = Live.detail
                val msg = when {
                    // (why it stopped, in full: the status line above is one line)
                    Live.state == Live.State.FAILED && !detail.isNullOrBlank() -> T("Stopped: {reason}", "reason" to detail)
                    Live.state == Live.State.IDLE || Live.state == Live.State.ENDED || Live.state == Live.State.FAILED ->
                        T("Press Start translating: the picture shows here once the console is connected.")
                    // (the capture card: which way it's being read)
                    Live.state == Live.State.CONNECTING && !detail.isNullOrBlank() -> detail
                    else -> T("Waiting for the console's picture…")
                }
                val color = if (Live.state == Live.State.FAILED && !detail.isNullOrBlank()) 0xffff8a80.toInt() else k.muted
                stageMsg.addView(k.text(msg, k.base - 1.5f, color).apply { gravity = Gravity.CENTER; setPadding(k.dp(20), k.dp(4), k.dp(20), 0) })
                stageMsg.background = null
            }
            else -> stageMsg.visibility = View.GONE
        }
    }

    fun picture(b: Bitmap) {
        recognizeOverlay(b)
        // (full screen: only it, the Play tab's preview is hidden behind it)
        full?.let {
            it.picture = b
            return
        }
        val had = preview.picture != null
        preview.picture = b
        if (!had) {
            stageMessage()
            // (the phone already sideways when the picture came: full screen now)
            if (h.act.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) turned(true)
        }
    }

    fun overlayPicture(b: Bitmap) {
        recognizeOverlay(b, recycleBitmap = true)
    }

    fun cameraMode(active: Boolean) {
        cameraOverlayActive = active && Prefs(h.act).preview && cfg.bool("device_overlays", true)
        cameraPreview.visibility = if (active) View.VISIBLE else View.GONE
        preview.transparent = active
        preview.overVideo = !active
        if (cameraOverlayActive) {
            preview.pillBorderColor = Color.rgb(118, 255, 3)
            preview.translationFillCenter = true
            preview.bringToFront()
            refreshTranslationLabels()
        } else {
            preview.pillBorderColor = Prefs(h.act).pillBorderColor
            preview.translationFillCenter = false
            preview.translationLabels = emptyList()
            preview.drawTranslationLabels = false
            full?.translationFillCenter = false
            full?.pillBorderColor = Prefs(h.act).pillBorderColor
            full?.translationLabels = emptyList()
            full?.drawTranslationLabels = false
            cameraOverlayLabels = emptyList()
            cameraOverlayBlocks = emptyList()
            cameraOverlayWidth = 0
            cameraOverlayHeight = 0
            cameraTranslations.evictAll()
            cameraTranslationsInFlight.clear()
        }
        stageMessage()
    }

    fun wantsCameraOverlayOcr(): Boolean = cameraOverlayActive

    /** Full-frame camera OCR results and their upright-image dimensions, delivered on Main. */
    fun cameraTextBlocks(blocks: List<RecognizedTextBlock>, imageWidth: Int, imageHeight: Int) {
        if (!cameraOverlayActive || imageWidth <= 0 || imageHeight <= 0) return
        cameraOverlayWidth = imageWidth
        cameraOverlayHeight = imageHeight
        cameraOverlayAspectRatio = imageWidth.toFloat() / imageHeight
        cameraOverlayBlocks = blocks
        blocks.forEach { block ->
            val text = block.text.trim()
            if (text.isEmpty()) return@forEach
            val key = "${cfg.str("target_lang", "ar")}\u0000$text"
            val translated = cameraTranslations.get(key)
            if (translated.isNullOrBlank() && cameraTranslationsInFlight.add(key)) {
                val target = cfg.str("target_lang", "ar")
                val apiKey = cfg.str("deepl_key").trim()
                try {
                    cameraTranslationExecutor.execute {
                        try {
                            val result = LiveCameraTranslator.translate(text, target, apiKey)
                            h.ui {
                                cameraTranslationsInFlight.remove(key)
                                cameraTranslations.put(key, result)
                                if (cameraOverlayActive) {
                                    rebuildCameraOverlayLabels()
                                    applyCameraOverlayLabels()
                                }
                            }
                        } catch (e: Exception) {
                            cameraTranslationsInFlight.remove(key)
                            android.util.Log.w("PlayPanel", "camera overlay translation failed", e)
                        }
                    }
                } catch (e: java.util.concurrent.RejectedExecutionException) {
                    cameraTranslationsInFlight.remove(key)
                    android.util.Log.w("PlayPanel", "camera overlay translation executor is closed", e)
                }
            }
        }
        rebuildCameraOverlayLabels()
        applyCameraOverlayLabels()
    }

    private fun rebuildCameraOverlayLabels() {
        val imageWidth = cameraOverlayWidth
        val imageHeight = cameraOverlayHeight
        if (imageWidth <= 0 || imageHeight <= 0) {
            cameraOverlayLabels = emptyList()
            return
        }
        cameraOverlayLabels = cameraOverlayBlocks.mapNotNull { block ->
            val text = block.text.trim()
            val translated = cameraTranslations.get("${cfg.str("target_lang", "ar")}\u0000$text")
                ?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            PreviewView.TranslationLabel(
                translated,
                (block.left.toFloat() / imageWidth).coerceIn(0f, 1f),
                (block.top.toFloat() / imageHeight).coerceIn(0f, 1f),
                (block.right.toFloat() / imageWidth).coerceIn(0f, 1f),
                (block.bottom.toFloat() / imageHeight).coerceIn(0f, 1f),
            )
        }
    }

    private fun applyCameraOverlayLabels() {
        if (!cameraOverlayActive) return
        preview.translationAspectRatio = cameraOverlayAspectRatio
        preview.translationFillCenter = true
        preview.pillBorderColor = Color.rgb(118, 255, 3)
        preview.translationLabels = cameraOverlayLabels
        preview.drawTranslationLabels = cfg.bool("device_overlays", true)
        preview.visibility = View.VISIBLE
        preview.invalidate()
        full?.translationAspectRatio = cameraOverlayAspectRatio
        full?.translationFillCenter = true
        full?.pillBorderColor = Color.rgb(118, 255, 3)
        full?.translationLabels = cameraOverlayLabels
        full?.drawTranslationLabels = cfg.bool("device_overlays", true)
        full?.invalidate()
    }

    /** The full screen's state pill (what is happening) and its read rate, while it is open. */
    private fun fullState() {
        val t = fullStatus ?: return
        val (st, color) = h.status()
        t.text = if (Live.state == Live.State.READING) T("Translating") else st
        fullDot?.background = k.round(color, 999)
        val r = App.reader
        fullStats?.text = if (r != null && Live.state == Live.State.READING) T("{n} read · {ms} ms", "n" to r.read, "ms" to r.lastMs) else ""
    }

    override fun tick() {
        fullState()
        // (the TVs' online dots: asked again every few seconds)
        if (++ticks % 3 == 0) listTvs()
        val r = App.reader
        stats.text = if (r != null && Live.state == Live.State.READING) T("{n} read · {ms} ms", "n" to r.read, "ms" to r.lastMs) + r.levels.let { if (it.isEmpty()) "" else " · $it" } else ""
        stats.visibility = if (stats.text.isEmpty() || !cfg.bool("fps_badge", false)) View.GONE else View.VISIBLE
        val ss = App.streamStats
        val reading = r != null && Live.state == Live.State.READING
        val line = if (ss != null && reading) ss.line(android.os.SystemClock.elapsedRealtime(), r!!.shown) else ""
        // (the Xbox's Home check, also while paused: what the console says is in front, or why it can't be asked)
        val check = Live.xboxCheck?.takeIf { reading }?.let { T("Xbox in front: {app}", "app" to it) }
        // (the capture card: the picture it sends, "MJPEG 1920x1080@30", and the modes it tried before)
        val card = Live.cardMode?.takeIf { reading }
        streamLine.text = listOf(line, check ?: "", card ?: "").filter { it.isNotEmpty() }.joinToString(" · ")
        streamLine.visibility = if (streamLine.text.isEmpty()) View.GONE else View.VISIBLE
    }

    // ---- what is running, at a glance: the source, the translator and the read areas, each to its screen
    private fun glance() {
        glance.removeAllViews()
        val console = Prefs(h.act).console
        val ps = Ps5.saved(h.act)
        val source = when (console) {
            "ps5" -> if (ps != null) "PlayStation 5 · ${ps.nickname.ifEmpty { ps.host }}" else T("PlayStation 5 (not linked yet)")
            "xbox" -> "Xbox"
            "card" -> T("Capture card")
            "camera" -> "Camera (الكاميرا)"
            else -> T("Not chosen yet")
        }
        val sourceNote = when {
            console == "ps5" && !Chiaki.available -> T("PS Remote Play isn't in this build of the app.")
            Live.state == Live.State.READING -> T("Reading the game")
            else -> ""
        }
        glance.addView(glanceLine(R.drawable.ic_source, T("Picture source"), source + if (sourceNote.isEmpty()) "" else " · $sourceNote") { h.go("source") })
        val lang = langs.firstOrNull { it.code == cfg.str("target_lang", "ar") }
        val engine = Schema.engineName(cfg.str("engine", "local"))
        glance.addView(glanceLine(R.drawable.ic_translator, T("Language"), (lang?.name ?: cfg.str("target_lang")) + " · " + engine) { h.go("translator") })
        glance.addView(glanceLine(R.drawable.ic_areas, T("Reading frame"), T("Neon OCR region · drag to resize")) {})
    }

    private fun glanceLine(icon: Int, key: String, value: String, change: () -> Unit): View =
        k.row(
            k.icon(icon, k.orange, 20),
            k.grow(k.text(value, k.base, k.text).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }),
            k.chevron(),
            gap = 12,
        ).apply {
            contentDescription = "$key: $value"
            minimumHeight = k.dp(44)
            setPadding(0, k.dp(4), 0, k.dp(4))
            isClickable = true
            setOnClickListener { change() }
        }

    // ---- Show on: this phone's overlay and each connected TV, each on or off at once while translating
    private fun listTvs() {
        h.io {
            val list = try { App.core.pairedTvs() } catch (e: Exception) { emptyList() }
            h.ui {
                if (list != tvs || outputs.childCount == 0 || allOffShown != !cfg.bool("overlays_enabled", true)) {
                    tvs = list
                    outputsCard()
                }
            }
        }
    }

    private fun outputsCard() {
        outputs.removeAllViews()
        val ic = k.icon(R.drawable.ic_show, k.accentUi, 20).apply {
            background = k.round(k.accentSoft, 10)
            setPadding(k.dp(8), k.dp(8), k.dp(8), k.dp(8))
            layoutParams = LinearLayout.LayoutParams(k.dp(38), k.dp(38))
            scaleType = android.widget.ImageView.ScaleType.CENTER
        }
        val body = k.column(k.label(T("Show on")))
        body.addView(k.switch(T("Overlays on this phone"), cfg.bool("device_overlays", true), small = true) {
            cfg.put("device_overlays", it, now = true)
        })
        for (tv in tvs) {
            body.addView(k.switch("📺 " + tv.name + if (tv.online == true) "  ●" else "", tv.on, small = true) { on ->
                tvs = tvs.map { t -> if (t.id == tv.id) t.copy(on = on) else t }
                h.io { App.core.setTvOn(tv.id, on) }
            })
        }
        val allOff = !cfg.bool("overlays_enabled", true)
        allOffShown = allOff
        body.addView(k.muted(
            if (allOff) T("Overlays are off for everything: turn on Overlays at the top.") else T("Turn each one on or off at any time, even while translating."),
            small = true,
        ).apply { if (allOff) setTextColor(k.warn) })
        outputs.addView(k.row(ic, k.grow(body), k.link(T("Change")) { h.go("show") }, gap = 12).apply {
            background = k.round(k.panel, 22, k.line)
            setPadding(k.dp(12), k.dp(12), k.dp(8), k.dp(12))
            gravity = android.view.Gravity.TOP
        })
    }

    // ---- the live translations: newest first, the English small above its translation
    override fun lines() {
        val all = App.core.lines(40)
        val ls = all.filter { it.id > clearedAt }.asReversed()
        val rtl = langs.firstOrNull { it.code == cfg.str("target_lang", "ar") }?.rtl ?: true
        // what each area shows now, drawn on the preview (gone when the game's text goes)
        preview.shown = App.core.onScreen()
        full?.shown = preview.shown
        refreshTranslationLabels(useCacheFallback = false)
        log.removeAllViews()
        if (ls.isEmpty()) {
            lineViews.clear()
            log.addView(k.muted(T("Translations appear here as the game shows text."), small = true).apply {
                gravity = Gravity.CENTER
                setPadding(0, k.dp(14), 0, k.dp(14))
            })
            return
        }
        val visible = ls.take(30)
        val ids = visible.mapTo(HashSet<Long>()) { it.id }
        lineViews.keys.retainAll(ids)
        for (l in visible) {
            val cached = lineViews.getOrPut(l.id) { lineView(rtl) }
            updateLineView(cached, l, rtl)
            log.addView(cached.root)
        }
    }

    private fun lineView(rtl: Boolean): CachedLineView {
        val original = k.text("", k.base - 1f, k.muted).apply { textDirection = View.TEXT_DIRECTION_LTR }
        val translation = k.text("", k.base + 2.5f, k.text, if (rtl) k.font("Tajawal-Bold.ttf") else k.bold).apply {
            textDirection = if (rtl) View.TEXT_DIRECTION_RTL else View.TEXT_DIRECTION_LTR
            gravity = Gravity.CENTER
        }
        val root = k.column(original, translation).apply { setPadding(0, k.dp(8), 0, k.dp(8)) }
        return CachedLineView(root, original, translation)
    }

    private fun updateLineView(cached: CachedLineView, line: Line, rtl: Boolean) {
        if (cached.original.text.toString() != line.original) cached.original.text = line.original
        cached.translation.textDirection = if (rtl) View.TEXT_DIRECTION_RTL else View.TEXT_DIRECTION_LTR
        cached.translation.typeface = if (rtl) k.font("Tajawal-Bold.ttf") else k.bold
        cached.translation.setTextColor(Kit.parse(cfg.style().optString("text_color", "#ffffff")))
        val value = line.translated.ifEmpty { "…" }
        if (cached.translation.text.toString() == value) return
        if (!Prefs(h.act).colorPlayStationButtons) {
            cached.translation.text = value
            return
        }
        val styled = android.text.SpannableString(value)
        val prefs = Prefs(h.act)
        val colors = mapOf(
            '×' to prefs.buttonColor("cross", "#3b82f6"),
            '○' to prefs.buttonColor("circle", "#ef4444"),
            '△' to prefs.buttonColor("triangle", "#22c55e"),
            '□' to prefs.buttonColor("square", "#ec4899"),
        )
        for ((symbol, color) in colors) {
            val parsed = android.graphics.Color.parseColor(color)
            var at = styled.indexOf(symbol)
            while (at >= 0) {
                styled.setSpan(android.text.style.ForegroundColorSpan(parsed), at, at + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                at = styled.indexOf(symbol, at + 1)
            }
        }
        cached.translation.text = styled
    }

    private fun snapshot() {
        Snaps.take(h) { snap, err ->
            if (snap != null) Snaps.got(h, snap)
            else android.widget.Toast.makeText(h.act, T("Could not translate the picture: {e}", "e" to (err ?: "")), android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** Show the game preview full screen with OCR-positioned translation labels. */
    private fun liveFullScreen() {
        fullScreen(byTurning = false)
    }

    override fun close() {
        fullDialog?.dismiss()
        App.reader?.overlayPreview = null
        overlayOcrGeneration++
        pendingOverlayOcr.getAndSet(null)?.let(::releaseOverlayOcrFrame)
        overlayOcr.shutdownNow()
        cameraTranslationExecutor.shutdownNow()
    }

    private fun recognizeOverlay(bitmap: Bitmap, recycleBitmap: Boolean = false) {
        if (!cfg.bool("device_overlays", true) || App.core.lines(40).none { it.translated.isNotBlank() }) {
            overlayOcrGeneration++
            pendingOverlayOcr.getAndSet(null)?.let(::releaseOverlayOcrFrame)
            releaseOverlayOcrFrame(OverlayOcrFrame(bitmap, recycleBitmap, 0L))
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - overlayOcrAt < OVERLAY_OCR_INTERVAL_MS) {
            releaseOverlayOcrFrame(OverlayOcrFrame(bitmap, recycleBitmap, 0L))
            return
        }
        overlayOcrAt = now
        val generation = ++overlayOcrGeneration
        pendingOverlayOcr.getAndSet(OverlayOcrFrame(bitmap, recycleBitmap, generation))
            ?.let(::releaseOverlayOcrFrame)
        scheduleOverlayOcr()
    }

    private fun scheduleOverlayOcr() {
        if (!overlayOcrRunning.compareAndSet(false, true)) return
        try {
            overlayOcr.execute {
                try {
                    while (true) {
                        val frame = pendingOverlayOcr.getAndSet(null) ?: break
                        recognizeOverlayFrame(frame)
                    }
                } finally {
                    overlayOcrRunning.set(false)
                    if (pendingOverlayOcr.get() != null) scheduleOverlayOcr()
                }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            overlayOcrRunning.set(false)
            pendingOverlayOcr.getAndSet(null)?.let(::releaseOverlayOcrFrame)
            android.util.Log.w("PlayPanel", "preview overlay OCR executor is closed", e)
        }
    }

    private fun recognizeOverlayFrame(frame: OverlayOcrFrame) {
        val source = frame.bitmap
        var scaled: Bitmap? = null
        try {
            val width = minOf(source.width, OVERLAY_OCR_MAX_WIDTH)
            val height = if (width == source.width) source.height else maxOf(1L, source.height.toLong() * width / source.width).toInt()
            val image = if (width == source.width) source else {
                Bitmap.createScaledBitmap(source, width, height, true).also { scaled = it }
            }
            val bytes = ByteArray(width * height * 4)
            image.copyPixelsToBuffer(ByteBuffer.wrap(bytes))
            val blocks = App.recognizer.recognizeBlocks(bytes, width, height)
            h.ui {
                if (frame.generation != overlayOcrGeneration) return@ui
                overlayBlocks = blocks
                overlayImageWidth = width
                overlayImageHeight = height
                refreshTranslationLabels()
            }
        } catch (e: Exception) {
            android.util.Log.w("PlayPanel", "preview overlay OCR failed", e)
        } finally {
            scaled?.takeIf { !it.isRecycled }?.recycle()
            releaseOverlayOcrFrame(frame)
        }
    }

    private fun releaseOverlayOcrFrame(frame: OverlayOcrFrame) {
        if (frame.recycle && !frame.bitmap.isRecycled) frame.bitmap.recycle()
    }

    private fun refreshTranslationLabels(useCacheFallback: Boolean = true) {
        if (cameraOverlayActive) {
            applyCameraOverlayLabels()
            return
        }
        val enabled = cfg.bool("device_overlays", true)
        if (!enabled) {
            preview.translationLabels = emptyList()
            full?.translationLabels = emptyList()
            preview.drawTranslationLabels = false
            full?.drawTranslationLabels = false
            return
        }
        val imageWidth = overlayImageWidth
        val imageHeight = overlayImageHeight
        val aspect = if (imageWidth > 0 && imageHeight > 0) imageWidth.toFloat() / imageHeight else 0f
        preview.translationAspectRatio = aspect
        full?.translationAspectRatio = aspect
        val labels = if (imageWidth <= 0 || imageHeight <= 0) emptyList() else {
            val active = App.core.lines(40)
                .groupBy { it.areaId }
                .values
                .mapNotNull { it.maxByOrNull(Line::id) }
                .filter { it.original.isNotBlank() && it.translated.isNotBlank() }
            val activeKeys = HashSet<String>()
            active.flatMap { line ->
                val source = tokens(line.original)
                if (source.isEmpty()) return@flatMap emptyList()
                val key = "${cfg.str("target_lang", "ar")}:${source.joinToString(" ")}"
                activeKeys.add(key)
                val hits = ArrayList<PreviewView.TranslationLabel>()
                for (bounds in matchedBounds(source, overlayBlocks, imageWidth, imageHeight)) {
                    val cached = CachedOverlayLabel(line.translated, bounds.left, bounds.top, bounds.right, bounds.bottom)
                    overlayLabelCache.put(key, cached)
                    hits.add(PreviewView.TranslationLabel(line.translated, bounds.left, bounds.top, bounds.right, bounds.bottom))
                }
                if (hits.isNotEmpty()) hits
                else if (useCacheFallback) {
                    overlayLabelCache.get(key)?.let { cached ->
                        val refreshed = cached.copy(text = line.translated)
                        overlayLabelCache.put(key, refreshed)
                        listOf(PreviewView.TranslationLabel(refreshed.text, refreshed.left, refreshed.top, refreshed.right, refreshed.bottom))
                    } ?: emptyList()
                } else emptyList()
            }.toMutableList().apply {
                if (!useCacheFallback) {
                    val languagePrefix = "${cfg.str("target_lang", "ar")}:"
                    for ((key, cached) in overlayLabelCache.snapshot()) {
                        if (!key.startsWith(languagePrefix) || key in activeKeys) continue
                        val source = tokens(key.removePrefix(languagePrefix))
                        for (bounds in matchedBounds(source, overlayBlocks, imageWidth, imageHeight)) {
                            val refreshed = cached.copy(left = bounds.left, top = bounds.top, right = bounds.right, bottom = bounds.bottom)
                            overlayLabelCache.put(key, refreshed)
                            add(PreviewView.TranslationLabel(refreshed.text, bounds.left, bounds.top, bounds.right, bounds.bottom))
                        }
                    }
                }
            }
        }
        preview.translationLabels = labels
        full?.translationLabels = labels
        preview.drawTranslationLabels = true
        full?.drawTranslationLabels = true
    }

    private fun tokens(text: String): List<String> =
        Regex("[\\p{L}\\p{N}]+").findAll(text.lowercase()).map { it.value }.toList()

    private fun matchedBounds(
        source: List<String>,
        blocks: List<RecognizedTextBlock>,
        imageWidth: Int,
        imageHeight: Int,
    ): List<RectF> {
        if (source.isEmpty() || imageWidth <= 0 || imageHeight <= 0) return emptyList()
        return blocks.mapNotNull { block ->
            val blockTokens = tokens(block.text)
            val found = blockTokens.size >= source.size &&
                (0..blockTokens.size - source.size).any { start ->
                    source.indices.all { blockTokens[start + it] == source[it] }
                }
            if (!found) return@mapNotNull null
            val left = block.left.coerceIn(0, imageWidth)
            val top = block.top.coerceIn(0, imageHeight)
            val right = block.right.coerceIn(0, imageWidth)
            val bottom = block.bottom.coerceIn(0, imageHeight)
            if (right <= left || bottom <= top) return@mapNotNull null
            RectF(
                left.toFloat() / imageWidth,
                top.toFloat() / imageHeight,
                right.toFloat() / imageWidth,
                bottom.toFloat() / imageHeight,
            )
        }
    }

    private companion object {
        const val OVERLAY_OCR_INTERVAL_MS = 650L
        const val OVERLAY_OCR_MAX_WIDTH = 960
    }

    // ---- start / stop (the phone connects to the console; the desktop reads a window)
    private fun startOrStop() {
        val running = Live.state in listOf(Live.State.STARTING, Live.State.CONNECTING, Live.State.READING)
        if (running) {
            TranslateService.stop(h.act)
            return
        }
        when (Prefs(h.act).console) {
            "ps5" -> TranslateService.start(h.act, TranslateService.Source.PS5)
            "xbox" -> if (Prefs(h.act).xboxWebPlayer) XboxActivity.open(h.act) else TranslateService.start(h.act, TranslateService.Source.XBOX)
            // (the card is a camera to Android: its permission first, then MainActivity starts it)
            // (and the microphone's for its sound, asked once with it: without it, the picture alone)
            "card" -> {
                val ask = listOfNotNull(
                    android.Manifest.permission.CAMERA.takeIf { h.act.checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED },
                    android.Manifest.permission.RECORD_AUDIO.takeIf {
                        Prefs(h.act).cardSound && !Prefs(h.act).cardSoundAsked && h.act.checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED
                    },
                )
                if (ask.isEmpty()) TranslateService.start(h.act, TranslateService.Source.CARD)
                else {
                    if (android.Manifest.permission.RECORD_AUDIO in ask) Prefs(h.act).cardSoundAsked = true
                    h.act.requestPermissions(ask.toTypedArray(), MainActivity.ASK_CAMERA)
                }
            }
            "camera" -> {
                if (h.act.checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    TranslateService.start(h.act, TranslateService.Source.CAMERA)
                } else {
                    h.act.requestPermissions(arrayOf(android.Manifest.permission.CAMERA), MainActivity.ASK_CAMERA)
                }
            }
            else -> h.go("source")
        }
    }

    /** A full-screen preview opened by rotation closes again when the phone is upright. */
    fun turned(landscape: Boolean) {
        if (landscape) {
            if (fullDialog == null && preview.picture != null && Prefs(h.act).preview) fullScreen(byTurning = true)
        } else if (fullByTurning) {
            fullDialog?.dismiss()
        }
    }

    /** The full-screen picture and its OCR-positioned translation labels. */
    /** [v]'s surface given to the stream to draw its video in ([VideoOut]) while it's there, when [mine] says it's the one shown. */
    private fun showVideo(v: android.view.SurfaceView, mine: () -> Boolean) {
        v.holder.addCallback(object : android.view.SurfaceHolder.Callback {
            override fun surfaceCreated(holder: android.view.SurfaceHolder) {
                if (mine()) VideoOut.set(holder.surface)
            }

            override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) {}

            override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {
                VideoOut.clear(holder.surface)
            }
        })
    }

    private fun pinOver(page: View, picture: View) {
        picture.addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
            val lp = page.layoutParams as FrameLayout.LayoutParams
            // (from the left edge, whatever the app's language: in Arabic the layout runs right to left, START is
            // the right edge, and the left margin was dropped — the page sat one black bar's width to the right of
            // a picture narrower than the screen, its translations off their lines)
            val left = Gravity.TOP or Gravity.LEFT
            if (lp.width != r - l || lp.height != b - t || lp.leftMargin != v.left || lp.topMargin != v.top || lp.gravity != left) {
                lp.gravity = left
                lp.width = r - l
                lp.height = b - t
                lp.leftMargin = v.left
                lp.topMargin = v.top
                page.post { page.layoutParams = lp }
            }
        }
    }

    private fun fullScreen(byTurning: Boolean = false) {
        if (fullDialog != null) return
        val d = Dialog(h.act, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val cameraFullscreen = Prefs(h.act).console == "camera" && cameraPreview.visibility == View.VISIBLE
        val cameraParent = if (cameraFullscreen) cameraPreview.parent as? ViewGroup else null
        val cameraIndex = cameraParent?.indexOfChild(cameraPreview) ?: -1
        val cameraLayout = cameraPreview.layoutParams
        if (cameraParent != null) cameraParent.removeView(cameraPreview)
        // The labels and their OCR positions follow the game picture into full screen.
        val big = PreviewView(k, cfg).apply {
            picture = preview.picture
            shown = preview.shown
            rtl = preview.rtl
            drawText = false
            translationLabels = preview.translationLabels
            drawTranslationLabels = preview.drawTranslationLabels
            translationAspectRatio = preview.translationAspectRatio
            translationFillCenter = cameraOverlayActive
            pillBorderColor = if (cameraOverlayActive) Color.rgb(118, 255, 3) else preview.pillBorderColor
            overVideo = true
            transparent = cameraFullscreen
        }
        val framePrefs = Prefs(h.act)
        val bigFrame = NeonReadingFrameView(k).apply {
            setFractions(
                framePrefs.readingFrameX,
                framePrefs.readingFrameY,
                framePrefs.readingFrameW,
                framePrefs.readingFrameH,
            )
            visibility = if (framePrefs.readingFrameEnabled) View.VISIBLE else View.GONE
            changed = { frameX, frameY, w, h ->
                framePrefs.readingFrameX = frameX
                framePrefs.readingFrameY = frameY
                framePrefs.readingFrameW = w
                framePrefs.readingFrameH = h
                readingFrame.setFractions(frameX, frameY, w, h)
                syncReadingFrame(frameX, frameY, w, h)
            }
        }
        // (the stream's video full screen, under the picture: see the Play tab's)
        val bigVideo = android.view.SurfaceView(h.act).apply {
            if (cameraFullscreen) visibility = View.GONE
        }
        showVideo(bigVideo) { true }
        // (the controls over the picture: close and snapshot at one end, the state at the other; a tap on the
        // picture hides or shows them, and they hide by themselves after a few seconds)
        val dot = View(h.act).apply { layoutParams = LinearLayout.LayoutParams(k.dp(8), k.dp(8)) }
        val stText = k.text("", k.base - 1f, Color.WHITE, k.bold).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; maxWidth = k.dp(260) }
        val fps = k.text("", k.base - 1f, Color.WHITE, k.bold).apply {
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
            textDirection = View.TEXT_DIRECTION_LTR
        }
        fun round(icon: Int, desc: String, click: () -> Unit) = k.iconButton(icon, desc, click).apply {
            setImageDrawable(k.tinted(icon, Color.WHITE, 22))
            background = k.round(0x66000000, 999, 0x33ffffff)
            layoutParams = LinearLayout.LayoutParams(k.dp(52), k.dp(52))
        }
        val buttons = k.row(
            round(R.drawable.ic_camera, T("Translate the whole picture")) { snapshot() },
            // (close at the screen's edge)
            round(R.drawable.ic_close, T("Close")) { d.dismiss() },
            gap = 10,
        )
        val state = k.row(fps, k.row(dot, stText, gap = 8).apply {
            background = k.round(0x88000000.toInt(), 999, 0x33ffffff)
            setPadding(k.dp(14), k.dp(10), k.dp(16), k.dp(10))
        }, gap = 14)
        val controls = FrameLayout(h.act).apply {
            layoutDirection = if (T.rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            addView(state, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
            addView(buttons, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
            setPadding(k.dp(20), k.dp(16), k.dp(20), k.dp(16))
            // (clear of the system bars and a camera cutout: a navigation bar at the side in landscape,
            // a punch hole at the top, would cover the close button and the state otherwise)
            setOnApplyWindowInsetsListener { v, insets ->
                val (l, t, r) = if (android.os.Build.VERSION.SDK_INT >= 30) {
                    // (the bars are hidden: their room while a swipe shows them, and the cutout's)
                    val i = insets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.displayCutout()).let { c ->
                        val b = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                        android.graphics.Insets.max(c, b)
                    }
                    Triple(i.left, i.top, i.right)
                } else {
                    @Suppress("DEPRECATION")
                    Triple(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight)
                }
                v.setPadding(k.dp(20) + l, k.dp(16) + t, k.dp(20) + r, k.dp(16))
                insets
            }
        }
        val hide = Runnable { controls.animate().alpha(0f).setDuration(250).withEndAction { controls.visibility = View.GONE } }
        fun showControls() {
            controls.animate().cancel()
            controls.visibility = View.VISIBLE
            controls.alpha = 1f
            controls.removeCallbacks(hide)
            controls.postDelayed(hide, 4000)
        }
        // (the page exactly over the picture: given the picture's size and place each time it's laid out;
        // a touch on the controls goes to them, any other one to the picture: it hides or shows them)
        val root = object : FrameLayout(h.act) {
            override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
                if (controls.visibility == View.VISIBLE) {
                    val hit = android.graphics.Rect()
                    for (v in listOf(buttons, state)) {
                        v.getGlobalVisibleRect(hit)
                        if (hit.contains(ev.rawX.toInt(), ev.rawY.toInt())) return false
                    }
                }
                return true
            }
        }.apply {
            setBackgroundColor(Color.BLACK)
            if (cameraFullscreen) addView(cameraPreview, FrameLayout.LayoutParams(-1, -1))
            addView(bigVideo, FrameLayout.LayoutParams(0, 0, Gravity.TOP or Gravity.START))
            addView(big, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            addView(bigFrame, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            addView(controls, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
            setOnClickListener { if (controls.visibility == View.VISIBLE) hide.run() else showControls() }
        }
        fullControls = controls
        fullStatus = stText
        fullDot = dot
        fullStats = fps
        fullState()
        showControls()
        pinOver(bigVideo, big)
        pinOver(bigFrame, big)
        d.setContentView(root)
        val before = h.act.requestedOrientation
        if (!byTurning) h.act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        d.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        d.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        // (the system bars hidden, as a video player does: a swipe from the edge shows them for a moment;
        // a navigation bar left showing covered the picture's bottom, or the close button at the side)
        d.window?.let { w ->
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                w.attributes = w.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
            }
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false)
                w.insetsController?.let { c ->
                    c.hide(android.view.WindowInsets.Type.systemBars())
                    c.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            } else {
                @Suppress("DEPRECATION")
                w.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            }
        }
        val dm = h.act.resources.displayMetrics
        Reader.previewWidth = maxOf(dm.widthPixels, dm.heightPixels).coerceIn(Reader.PREVIEW_WIDTH, 1920)
        full = big
        fullDialog = d
        fullByTurning = byTurning
        d.setOnDismissListener {
            full = null
            fullControls = null
            fullStatus = null
            fullDot = null
            fullStats = null
            fullDialog = null
            fullByTurning = false
            Reader.previewWidth = Reader.PREVIEW_WIDTH
            if (cameraFullscreen) {
                (cameraPreview.parent as? ViewGroup)?.removeView(cameraPreview)
                cameraParent?.addView(cameraPreview, cameraIndex.coerceIn(0, cameraParent.childCount), cameraLayout)
            }
            // (the video back on the Play tab's preview)
            video.holder.surface?.takeIf { it.isValid }?.let { VideoOut.set(it) }
            if (!byTurning) h.act.requestedOrientation = before
            big.picture?.let { preview.picture = it }
        }
        d.show()
    }
}
