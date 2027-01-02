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
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.vitranslator.phone.App
import app.vitranslator.phone.PillBorder
import app.vitranslator.phone.Prefs
import app.vitranslator.phone.R
import app.vitranslator.phone.core.Line
import app.vitranslator.phone.ps.Ps5
import app.vitranslator.phone.ps.VideoOut
import app.vitranslator.phone.ps.chiaki.Chiaki
import app.vitranslator.phone.read.Reader
import app.vitranslator.phone.read.RecognizedTextBlock
import app.vitranslator.phone.read.Story
import app.vitranslator.phone.run.Live
import app.vitranslator.phone.run.TranslateService
import app.vitranslator.phone.xbox.XboxActivity
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.util.concurrent.Executors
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
    private val lineViews = LinkedHashMap<Long, CachedLineView>()
    private val overlayOcr = Executors.newSingleThreadExecutor { task ->
        Thread(task, "preview-overlay-ocr").apply { isDaemon = true }
    }
    @Volatile private var overlayOcrAt = 0L
    @Volatile private var overlayOcrGeneration = 0L
    private data class OverlayOcrFrame(val bitmap: Bitmap, val recycle: Boolean, val generation: Long)
    private val pendingOverlayOcr = AtomicReference<OverlayOcrFrame?>()
    private val overlayOcrRunning = AtomicBoolean(false)

    /** the AR pills over the picture: the camera's and every stream's translations, drawn alike */
    private val ar = ArOverlay(
        post = { task -> h.ui { task() } },
        language = { cfg.str("target_lang", "ar") },
        deeplKey = { cfg.str("deepl_key").trim() },
        dialogueOnly = { Prefs(h.act).dialogueOnly },
        live = { liveTranslations() },
        shown = { labels, aspect -> arShown(labels, aspect) },
        onTranslated = { en, ar -> Story.add(h.act, en, ar) },
    )
    private var arLabels = emptyList<PreviewView.TranslationLabel>()
    private var arAspect = 0f

    /** the camera's preview is the picture (its own OCR runs on its frames) */
    @Volatile private var cameraOverlayActive = false

    /** lines older than this were cleared from the list (clear) */
    private var clearedAt = 0L

    /** the demo: which scene it is on, and the beat that brings the next one */
    private val demoSource = Demo()
    private var demoScene = 0
    private val demoBeat: Runnable = Runnable {
        if (!Prefs(h.act).demoMode) return@Runnable
        demoScene = (demoScene + 1) % Demo.count
        demoApply()
        preview.postDelayed(demoBeat, DEMO_BEAT_MS)
    }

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
            if (!it) ar.clear()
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
        // ---- the translation bubbles over the picture, their border, and what they carry
        val bubblePrefs = Prefs(h.act)
        val borderCard = pillBorderCard()
        val dialogue = settingsSwitchCard(
            icon = R.drawable.ic_translator,
            title = T("Dialogue only"),
            on = bubblePrefs.dialogueOnly,
            hint = ::dialogueHint,
        ) { on -> bubblePrefs.dialogueOnly = on }
        val bubbles = settingsSwitchCard(
            icon = R.drawable.ic_show,
            title = T("Translation bubbles"),
            on = bubblePrefs.bubbles,
            hint = ::bubblesHint,
        ) { on ->
            bubblePrefs.bubbles = on
            applyArLabels()
            setCardEnabled(borderCard, on)
            setCardEnabled(dialogue, on)
        }
        for (card in listOf(bubbles, borderCard, dialogue)) {
            add(card.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = k.dp(10) } })
        }
        add(storyCard().apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = k.dp(10) } })
        add(demoCard().apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = k.dp(10) } })
        // (a rebuild with the demo on: its picture and its beat come back with the tab)
        if (Prefs(h.act).demoMode) {
            preview.post {
                demoApply()
                preview.postDelayed(demoBeat, DEMO_BEAT_MS)
            }
        }
        setCardEnabled(borderCard, bubblePrefs.bubbles)
        setCardEnabled(dialogue, bubblePrefs.bubbles)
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

    /**
     * The demo: ready-made lines over a drawn game picture, so every button and every pill shape can be
     * shown, and filmed, with no console and no stream. The pills are the real ones.
     */
    private fun demoCard(): View {
        val prefs = Prefs(h.act)
        val on = prefs.demoMode
        val next = k.button(T("Another scene")) {
            demoScene = (demoScene + 1) % Demo.count
            demoApply()
        }.apply {
            isEnabled = on
            alpha = if (on) 1f else 0.5f
        }
        return k.column(
            k.row(
                k.iconChip(R.drawable.ic_play, k.orange, 36, 18),
                k.grow(k.text(T("Demo mode"), k.base + 1f, k.text, k.heavy)),
                k.switch("", on, small = true) { on -> demo(on) },
                gap = 10,
            ),
            k.text(
                T("Ready-made lines over a game picture: show every button and pill without a console."),
                k.base - 1.5f,
                k.muted,
            ).apply { setPadding(0, k.dp(6), 0, k.dp(10)) },
            next,
        ).apply {
            background = k.round(k.panel, 22, k.line)
            setPadding(k.dp(14), k.dp(12), k.dp(14), k.dp(12))
        }
    }

    /** The demo on: its picture and its pills, and the beat that brings the next line. */
    private fun demo(on: Boolean) {
        Prefs(h.act).demoMode = on
        preview.removeCallbacks(demoBeat)
        if (!on) {
            arLabels = emptyList()
            preview.translationLabels = emptyList()
            preview.picture = null
            preview.invalidate()
            full?.translationLabels = emptyList()
            full?.picture = null
            full?.invalidate()
            stageMessage()
        } else {
            // (the pills are the point of it: show the picture even with the preview switched off)
            Prefs(h.act).preview = true
            demoScene %= Demo.count
            demoApply()
            preview.postDelayed(demoBeat, DEMO_BEAT_MS)
        }
        h.rerender()
    }

    /** The scene on show: its picture, and the pills the app draws over it. */
    private fun demoApply() {
        val picture = demoSource.picture(demoScene)
        arAspect = Demo.ASPECT
        arLabels = demoSource.labels(demoScene)
        preview.picture = picture
        preview.overVideo = false
        full?.picture = picture
        applyArLabels()
        // (the demo shows the pills whether or not they are switched on for a real game)
        preview.drawTranslationLabels = true
        full?.drawTranslationLabels = true
        preview.invalidate()
        full?.invalidate()
        stageMsg.visibility = View.GONE
    }

    /**
     * The story so far: the lines that went by, to pick up where the player stopped, and the way back
     * to us when a line reads wrong (the game, the English and the Arabic it got).
     */
    private fun storyCard(): View {
        val last = k.text("", k.base - 1.5f, k.muted).apply { maxLines = 2 }
        fun paint() {
            val lines = Story.lines(h.act)
            last.text = lines.lastOrNull()?.ar?.takeIf { it.isNotBlank() }
                ?: T("Nothing read yet: start translating and the lines gather here.")
        }
        paint()
        return k.column(
            k.row(
                k.iconChip(R.drawable.ic_pages, k.accentUi, 36, 18),
                k.grow(k.text(T("Story"), k.base + 1f, k.text, k.heavy)),
                k.link(T("Clear story")) { Story.clear(h.act); paint() },
                gap = 10,
            ),
            k.text(T("Where you stopped: the lines of this game, kept on the phone."), k.base - 1.5f, k.muted)
                .apply { setPadding(0, k.dp(6), 0, k.dp(8)) },
            last,
            LinearLayout(h.act).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = k.dp(10) }
                addView(k.button(T("Story recap")) { recap() }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(
                    k.button(T("Report a translation")) { report() },
                    LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = k.dp(10) },
                )
            },
        ).apply {
            background = k.round(k.panel, 22, k.line)
            setPadding(k.dp(14), k.dp(12), k.dp(14), k.dp(12))
        }
    }

    /** The lines so far, newest last, with the way to copy or send them. */
    private fun recap() {
        val lines = Story.lines(h.act)
        val text = Story.recap(lines, System.currentTimeMillis())
        val body = k.text(
            text.ifEmpty { T("Nothing read yet: start translating and the lines gather here.") },
            k.base - 1f,
            k.text,
        ).apply { setPadding(0, k.dp(10), 0, 0) }
        val d = k.dialog(
            k.card(
                18,
                k.text(T("Story recap"), k.base + 2f, k.text, k.heavy),
                android.widget.ScrollView(h.act).apply {
                    addView(body)
                    layoutParams = LinearLayout.LayoutParams(-1, k.dp(260)).apply { topMargin = k.dp(8) }
                },
                k.button(T("Share")) { share(if (text.isEmpty()) body.text.toString() else text) }
                    .apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = k.dp(12) } },
            ),
        )
        d.show()
    }

    /** The last lines, pick the wrong one, and it goes back to us with the English it came from. */
    private fun report() {
        val game = Prefs(h.act).game
        val recent = Story.lines(h.act).takeLast(10).reversed()
        if (recent.isEmpty()) {
            android.widget.Toast.makeText(h.act, T("Nothing read yet: start translating and the lines gather here."), android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val list = k.column()
        val d = k.dialog(
            k.card(
                18,
                k.text(T("Which line reads wrong?"), k.base + 2f, k.text, k.heavy),
                android.widget.ScrollView(h.act).apply {
                    addView(list)
                    layoutParams = LinearLayout.LayoutParams(-1, k.dp(280)).apply { topMargin = k.dp(10) }
                },
            ),
        )
        for (line in recent) {
            list.addView(
                k.column(
                    k.text(line.ar, k.base, k.text, k.bold),
                    k.text(line.en, k.base - 2f, k.muted).apply { maxLines = 2 },
                ).apply {
                    setPadding(k.dp(10), k.dp(8), k.dp(10), k.dp(8))
                    background = k.round(k.panel2, 14)
                    isClickable = true
                    setOnClickListener {
                        d.dismiss()
                        share(Story.report(game, line))
                    }
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = k.dp(8) }
                },
            )
        }
        d.show()
    }

    private fun share(text: String) {
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(android.content.Intent.EXTRA_TEXT, text)
        }
        h.act.startActivity(android.content.Intent.createChooser(send, T("Send with")))
    }

    /**
     * The translation pills' look: the border on or off (off by default: a clean borderless dark
     * pill), and its colour, which can be changed at any time, even while translating. The sample
     * above the colours shows the choice as the pills over the picture draw it.
     */
    private fun pillBorderCard(): View {
        val prefs = Prefs(h.act)
        val sample = k.text(T("The game's line"), k.base - 1f, Color.WHITE, k.bold).apply {
            setPadding(k.dp(14), k.dp(6), k.dp(14), k.dp(6))
        }
        val chips = ArrayList<Pair<View, Int>>()
        val fills = ArrayList<Pair<View, String>>()
        fun paint() {
            val clear = prefs.pillFill == Prefs.PILL_CLEAR
            sample.background = if (clear) null else k.round(PillBorder.fill(prefs.pillOpacity), 999, prefs.pillBorder.takeIf { it != 0 }, 1.5)
            sample.setShadowLayer(if (clear) k.dp(3).toFloat() else 0f, 0f, 0f, Color.BLACK)
            for ((chip, color) in chips) {
                val on = prefs.pillBorderColor == color
                chip.background = k.round(k.panel2, 999, if (on) k.accentUi else k.line, if (on) 2 else 1)
            }
            for ((chip, fill) in fills) {
                val on = prefs.pillFill == fill
                chip.background = k.round(k.panel2, 999, if (on) k.accentUi else k.line, if (on) 2 else 1)
            }
        }
        val toggle = k.switch("", prefs.pillBorderEnabled, small = true) { on ->
            prefs.pillBorderEnabled = on
            paint()
            applyPillBorder()
        }.apply { contentDescription = T("Pill border") }
        val strip = LinearLayout(h.act).apply {
            orientation = LinearLayout.HORIZONTAL
            for (color in PillBorder.COLORS) {
                val name = when (color) {
                    PillBorder.NEON_BLUE -> "Neon Blue"
                    PillBorder.GREEN -> "Green"
                    PillBorder.WHITE -> "White"
                    else -> "Yellow"
                }
                val swatch = View(h.act).apply {
                    background = k.round(color, 999)
                    layoutParams = LinearLayout.LayoutParams(k.dp(12), k.dp(12))
                }
                val chip = k.row(swatch, k.text(T(name), k.base - 2f, k.text, k.bold), gap = 7).apply {
                    minimumHeight = k.dp(38)
                    setPadding(k.dp(12), k.dp(7), k.dp(12), k.dp(7))
                    contentDescription = T("{name} pill border", "name" to T(name))
                    isClickable = true
                }
                chips.add(chip to color)
                chip.setOnClickListener {
                    // (picking a colour shows it: the border comes on with it)
                    prefs.pillBorderColor = color
                    prefs.pillBorderEnabled = true
                    toggle.set(true)
                    paint()
                    applyPillBorder()
                }
                addView(chip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = k.dp(8) })
            }
        }
        val fillStrip = LinearLayout(h.act).apply { orientation = LinearLayout.HORIZONTAL }
        for ((fill, name) in listOf(
            Prefs.PILL_DARK to "Dark",
            Prefs.PILL_CLEAR to "Clear",
            Prefs.PILL_AUTO to "Auto",
        )) {
            val swatch = View(h.act).apply {
                background = if (fill == Prefs.PILL_CLEAR) k.round(k.panel, 999, k.muted, 1) else k.round(PillBorder.BACKGROUND, 999)
                layoutParams = LinearLayout.LayoutParams(k.dp(12), k.dp(12))
            }
            val chip = k.row(swatch, k.text(T(name), k.base - 2f, k.text, k.bold), gap = 7).apply {
                minimumHeight = k.dp(38)
                setPadding(k.dp(12), k.dp(7), k.dp(12), k.dp(7))
                isClickable = true
            }
            fills.add(chip to fill)
            chip.setOnClickListener {
                prefs.pillFill = fill
                paint()
                applyPillBorder()
            }
            fillStrip.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = k.dp(8) })
        }
        paint()
        return k.column(
            k.row(
                k.iconChip(R.drawable.ic_show, k.accentUi, 36, 18),
                k.grow(k.text(T("Pill border"), k.base + 1f, k.text, k.heavy)),
                toggle,
                gap = 10,
            ),
            k.text(T("Off: a clean borderless dark pill. Pick a colour to show it."), k.base - 1.5f, k.muted)
                .apply { setPadding(0, k.dp(6), 0, k.dp(10)) },
            sample,
            android.widget.HorizontalScrollView(h.act).apply {
                isHorizontalScrollBarEnabled = false
                addView(strip)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = k.dp(10) }
            },
            k.text(T("Pill fill: dark, clear, or Auto (spoken lines dark, menus clear)."), k.base - 1.5f, k.muted)
                .apply { setPadding(0, k.dp(10), 0, k.dp(6)) },
            fillStrip,
            k.text(T("Pill opacity"), k.base - 1.5f, k.muted).apply { setPadding(0, k.dp(10), 0, 0) },
            k.slider(10f, 100f, 5f, prefs.pillOpacity.toFloat(), { "${it.roundToInt()}%" }) { v ->
                prefs.pillOpacity = v.roundToInt()
                paint()
                applyPillBorder()
            },
        ).apply {
            background = k.round(k.panel, 22, k.line)
            setPadding(k.dp(14), k.dp(12), k.dp(14), k.dp(12))
        }
    }

    /** The pills' border as the user chose it now (see-through while it's off). */
    private fun applyPillBorder() {
        val prefs = Prefs(h.act)
        val border = prefs.pillBorder
        preview.pillBorderColor = border
        preview.pillFill = prefs.pillFill
        preview.pillOpacity = prefs.pillOpacity
        full?.pillBorderColor = border
        full?.pillFill = prefs.pillFill
        full?.pillOpacity = prefs.pillOpacity
    }

    /**
     * A card with a switch and the line that says what the switch does: the translation bubbles
     * themselves, and what they carry.
     */
    private fun settingsSwitchCard(
        icon: Int,
        title: String,
        on: Boolean,
        hint: (Boolean) -> String,
        changed: (Boolean) -> Unit,
    ): View {
        val text = k.text(hint(on), k.base - 1.5f, k.muted)
        lateinit var toggle: SwitchRow
        toggle = k.switch("", on, small = true) { now ->
            text.text = hint(now)
            changed(now)
        }.apply { contentDescription = title }
        return k.column(
            k.row(
                k.iconChip(icon, k.accentUi, 36, 18),
                k.grow(k.text(title, k.base + 1f, k.text, k.heavy)),
                toggle,
                gap = 10,
            ),
            text.apply { setPadding(0, k.dp(6), 0, 0) },
        ).apply {
            background = k.round(k.panel, 22, k.line)
            setPadding(k.dp(14), k.dp(12), k.dp(14), k.dp(12))
            isClickable = true
            setOnClickListener { toggle.performClick() }
        }
    }

    /** A card whose switch is off stays readable, not usable: what it sets needs the bubbles. */
    private fun setCardEnabled(card: View, on: Boolean) {
        card.alpha = if (on) 1f else 0.45f
        fun walk(v: View) {
            v.isEnabled = on
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(card)
    }

    private fun bubblesHint(on: Boolean): String = T(
        if (on) "The translated lines are drawn over the picture, each in its own dark pill."
        else "Nothing is drawn over the picture, and it isn't read for the pills: the game stays as it is.",
    )

    private fun dialogueHint(on: Boolean): String = T(
        if (on) "Only the game's spoken lines, near the bottom: HUD, menus and objectives stay as they are."
        else "Every line on the picture: HUD, menus and objectives too.",
    )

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
        val overlaysOnPhone = bubblesOn()
        preview.drawText = false
        preview.drawTranslationLabels = overlaysOnPhone
        applyPillBorder()
        val running = Live.state in listOf(Live.State.STARTING, Live.State.CONNECTING, Live.State.READING)
        val camera = Prefs(h.act).console == "camera"
        // (stopped: the picture goes — the stream's video surface kept its last frame on screen, frozen; hidden, its
        // surface goes with it, and a new one comes when it's shown again for the next stream)
        if (running != wasRunning) {
            wasRunning = running
            video.visibility = if (running && !camera) View.VISIBLE else View.INVISIBLE
            if (!running) {
                preview.picture = null
                ar.clear()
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
        if (Prefs(h.act).demoMode) {
            // (a real picture takes the demo's place)
            Prefs(h.act).demoMode = false
            preview.removeCallbacks(demoBeat)
        }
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
        cameraOverlayActive = active && Prefs(h.act).preview && bubblesOn()
        cameraPreview.visibility = if (active) View.VISIBLE else View.GONE
        preview.transparent = active
        preview.overVideo = !active
        if (cameraOverlayActive) {
            preview.bringToFront()
            applyArLabels()
        } else {
            ar.clear()
        }
        stageMessage()
    }

    /** The camera reads its own frames for the AR pills (no picture copy goes through the reader). */
    fun wantsArOverlay(): Boolean = cameraOverlayActive

    /** the player's live-translations switch: off, no picture is read and nothing is drawn */
    fun liveTranslations(): Boolean = cfg.bool("live_translations", true)

    /** A picture's OCR blocks and their dimensions, from the camera or a stream: the same pills for both. */
    fun arTextBlocks(blocks: List<RecognizedTextBlock>, imageWidth: Int, imageHeight: Int) {
        if (imageWidth <= 0 || imageHeight <= 0) return
        ar.read(blocks, imageWidth, imageHeight)
    }

    /** The pills of the blocks translated so far (main thread, from [ar]). */
    private fun arShown(labels: List<PreviewView.TranslationLabel>, aspect: Float) {
        arLabels = labels
        arAspect = aspect
        applyArLabels()
    }

    /** The translation bubbles are wanted now: their own switch, and the overlays' one. */
    private fun bubblesOn(): Boolean = Prefs(h.act).bubbles && cfg.bool("device_overlays", true)

    /** Draw the AR pills over the picture: the camera's and every stream's, the same way. */
    private fun applyArLabels() {
        val on = bubblesOn()
        preview.translationAspectRatio = arAspect
        preview.translationFillCenter = cameraOverlayActive
        preview.translationStretch = !cameraOverlayActive
        preview.translationLabels = arLabels
        preview.drawTranslationLabels = on
        preview.pillBorderColor = Prefs(h.act).pillBorder
        preview.pillFill = Prefs(h.act).pillFill
        preview.pillOpacity = Prefs(h.act).pillOpacity
        preview.visibility = View.VISIBLE
        preview.invalidate()
        full?.translationAspectRatio = arAspect
        full?.translationFillCenter = cameraOverlayActive
        full?.translationStretch = !cameraOverlayActive
        full?.translationLabels = arLabels
        full?.drawTranslationLabels = on
        full?.pillBorderColor = Prefs(h.act).pillBorder
        full?.pillFill = Prefs(h.act).pillFill
        full?.pillOpacity = Prefs(h.act).pillOpacity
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
        preview.removeCallbacks(demoBeat)
        fullDialog?.dismiss()
        App.reader?.overlayPreview = null
        overlayOcrGeneration++
        pendingOverlayOcr.getAndSet(null)?.let(::releaseOverlayOcrFrame)
        overlayOcr.shutdownNow()
        ar.close()
    }

    private fun recognizeOverlay(bitmap: Bitmap, recycleBitmap: Boolean = false) {
        if (!bubblesOn()) {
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
            if (!liveTranslations()) return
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
                arTextBlocks(blocks, width, height)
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

    private companion object {
        const val DEMO_BEAT_MS = 4000L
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
            translationLabels = arLabels
            drawTranslationLabels = preview.drawTranslationLabels
            translationAspectRatio = arAspect
            translationFillCenter = cameraOverlayActive
            translationStretch = !cameraOverlayActive
            pillBorderColor = Prefs(h.act).pillBorder
            pillFill = Prefs(h.act).pillFill
            pillOpacity = Prefs(h.act).pillOpacity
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
        // (the pills read so far go over the full screen's picture too)
        applyArLabels()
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
