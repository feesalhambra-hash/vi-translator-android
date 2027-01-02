package app.vitranslator.phone

import android.content.Context

/**
 * The translation pills' look: the dark rounded bubble a translated line is drawn in, and the border
 * around it. The border is off by default (a clean borderless pill), and its colour is the user's
 * pick from [COLORS].
 */
object PillBorder {
    /** the pill's fill: near-black, a little see-through */
    val BACKGROUND = 0xD9000000.toInt()

    val NEON_BLUE = 0xFF00E5FF.toInt()
    val GREEN = 0xFF76FF03.toInt()
    val WHITE = 0xFFFFFFFF.toInt()
    val YELLOW = 0xFFFFD600.toInt()

    /** the colours offered, in the order the settings show them */
    val COLORS = listOf(NEON_BLUE, GREEN, WHITE, YELLOW)

    /** the colour a new install starts with once the border is turned on */
    val DEFAULT = GREEN

    /** The border to draw: [color] while it's on, nothing (see-through) while it's off. */
    fun of(on: Boolean, color: Int): Int = if (on) color else 0

    /** The pill's fill at [opacity] percent: the dark bubble, more see-through the lighter it is. */
    fun fill(opacity: Int): Int = (opacity.coerceIn(0, 100) * 255 / 100 shl 24) or 0x000000
}

/** The user's choices, kept across runs. */
class Prefs(ctx: Context) {
    companion object {
        /** the pill as the dark bubble */
        const val PILL_DARK = "dark"

        /** the pill with no box, the game's own line showing through */
        const val PILL_CLEAR = "clear"

        /** spoken lines as the dark bar, everything else clear */
        const val PILL_AUTO = "auto"

        /** the fills offered, in the order the settings show them */
        val FILLS = listOf(PILL_DARK, PILL_CLEAR, PILL_AUTO)
    }

    private val p = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)

    /** "ps5", "xbox", "card" or "camera" ("" until chosen) */
    var console: String
        get() = p.getString("console", "") ?: ""
        set(v) = p.edit().putString("console", v).apply()

    var game: String
        get() = p.getString("game", "gta6") ?: "gta6"
        set(v) = p.edit().putString("game", v).apply()

    /** the language translated into */
    var language: String
        get() = p.getString("language", "ar") ?: "ar"
        set(v) = p.edit().putString("language", v).apply()

    /** the app's own language ("" for the phone's) */
    var uiLanguage: String
        get() = p.getString("ui_language", "") ?: ""
        set(v) = p.edit().putString("ui_language", v).apply()

    /** dark theme (the desktop's "theme" setting, kept here too for the first frame) */
    var dark: Boolean
        get() = p.getBoolean("dark", true)
        set(v) = p.edit().putBoolean("dark", v).apply()

    /** the live picture in the app (the header's Preview switch) */
    var preview: Boolean
        get() = p.getBoolean("preview", true)
        set(v) = p.edit().putBoolean("preview", v).apply()

    var stackedLines: Boolean
        get() = p.getBoolean("stacked_lines", false)
        set(v) = p.edit().putBoolean("stacked_lines", v).apply()

    /** Reading frame position as fractions of the game picture. */
    var readingFrameX: Float
        get() = p.getFloat("reading_frame_x", 0.05f)
        set(v) = p.edit().putFloat("reading_frame_x", v).apply()
    var readingFrameY: Float
        get() = p.getFloat("reading_frame_y", 0.58f)
        set(v) = p.edit().putFloat("reading_frame_y", v).apply()
    var readingFrameW: Float
        get() = p.getFloat("reading_frame_w", 0.90f)
        set(v) = p.edit().putFloat("reading_frame_w", v).apply()
    var readingFrameH: Float
        get() = p.getFloat("reading_frame_h", 0.32f)
        set(v) = p.edit().putFloat("reading_frame_h", v).apply()

    var readingFrameEnabled: Boolean
        get() = p.getBoolean("reading_frame_enabled", true)
        set(v) = p.edit().putBoolean("reading_frame_enabled", v).apply()

    var colorPlayStationButtons: Boolean
        get() = p.getBoolean("color_playstation_buttons", true)
        set(v) = p.edit().putBoolean("color_playstation_buttons", v).apply()

    var translationDisplayDefaultsApplied: Boolean
        get() = p.getBoolean("translation_display_defaults_applied", false)
        set(v) = p.edit().putBoolean("translation_display_defaults_applied", v).apply()

    fun buttonColor(button: String, default: String): String =
        p.getString("button_color_$button", default) ?: default

    fun setButtonColor(button: String, color: String) {
        p.edit().putString("button_color_$button", color).apply()
    }

    /** The border around live translation pills: off by default, a clean borderless dark pill. */
    var pillBorderEnabled: Boolean
        get() = p.getBoolean("pill_border_enabled", false)
        set(v) = p.edit().putBoolean("pill_border_enabled", v).apply()

    /** The border's colour, one of [PillBorder.COLORS] (anything else reads as [PillBorder.DEFAULT]). */
    var pillBorderColor: Int
        get() = p.getInt("pill_border_color", PillBorder.DEFAULT).takeIf { it in PillBorder.COLORS } ?: PillBorder.DEFAULT
        set(v) = p.edit().putInt("pill_border_color", v).apply()

    /**
     * How a pill is filled: [PILL_DARK] (the dark bubble), [PILL_CLEAR] (no box: the game's own line
     * shows through under the Arabic), or [PILL_AUTO], which draws a spoken line as a dark bar and
     * everything else clear, as the game videos show it.
     */
    var pillFill: String
        get() = p.getString("pill_fill", PILL_DARK)?.takeIf { it in FILLS } ?: PILL_DARK
        set(v) = p.edit().putString("pill_fill", v).apply()

    /** How solid the pill's fill is, in percent: 100 hides the line, and lower shows more of it. */
    var pillOpacity: Int
        get() = p.getInt("pill_opacity", 85).coerceIn(10, 100)
        set(v) = p.edit().putInt("pill_opacity", v.coerceIn(10, 100)).apply()

    /** The border to draw on a translation pill now (nothing while the border is off). */
    val pillBorder: Int
        get() = PillBorder.of(pillBorderEnabled, pillBorderColor)

    /** The demo: pre-made lines over a game-like picture, for showing the app without a console. */
    var demoMode: Boolean
        get() = p.getBoolean("demo_mode", false)
        set(v) = p.edit().putBoolean("demo_mode", v).apply()

    /**
     * The translation bubbles over the picture, on or off with their own switch: off draws nothing at
     * all over the game, which is also the way to keep the phone from reading pictures for nothing.
     */
    var bubbles: Boolean
        get() = p.getBoolean("translation_bubbles", true)
        set(v) = p.edit().putBoolean("translation_bubbles", v).apply()

    /**
     * The AR pills carry the game's dialogue only (the spoken lines near the bottom), not its HUD and
     * menus: on by default, as the pills are meant to read the story, and off shows every line.
     */
    var dialogueOnly: Boolean
        get() = p.getBoolean("dialogue_only", true)
        set(v) = p.edit().putBoolean("dialogue_only", v).apply()

    /** the screen last left: one of the bottom bar's (home, translator, source, show, more) or More's (profile, areas, pages, snapshot) */
    var lastScreen: String
        get() = p.getString("screen", "home") ?: "home"
        set(v) = p.edit().putString("screen", v).apply()

    /**
     * the PS5's and the Xbox's stream resolutions as this app kept them before the core's settings had
     * them (ps5_resolution, xbox_resolution in config.json now): 0 when never chosen. Only read, to move
     * them into the core once (App).
     */
    val savedPsResolution: Int
        get() = p.getInt("ps_resolution", 0)
    val savedXboxResolution: Int
        get() = p.getInt("xbox_resolution", 0)

    /** the Xbox through Microsoft's web player in the app (the old way: the screen stays on) instead of the app's own stream */
    var xboxWebPlayer: Boolean
        get() = p.getBoolean("xbox_web_player", false)
        set(v) = p.edit().putBoolean("xbox_web_player", v).apply()

    /**
     * the hardware video decoder's low-latency mode for Remote Play (Android 11's and the phone makers'
     * keys; the core's Streaming settings have no such setting, so it's kept here), off by default
     */
    var streamLowLatency: Boolean
        get() = p.getBoolean("stream_low_latency", false)
        set(v) = p.edit().putBoolean("stream_low_latency", v).apply()

    /**
     * how the capture card is read (CardStream.DRIVER_*): "auto" (as a camera when Android offers it,
     * else with the app's USB video driver), "camera" or "usb"
     */
    var cardDriver: String
        get() = p.getString("card_driver", "auto") ?: "auto"
        set(v) = p.edit().putString("card_driver", v).apply()

    /** the capture card's 4K picture (else 1080p, as the desktop's 4K switch) */
    var card4k: Boolean
        get() = p.getBoolean("card_4k", false)
        set(v) = p.edit().putBoolean("card_4k", v).apply()

    /** the microphone permission was asked for the card's sound once (Start doesn't ask again each time; the setting does) */
    var cardSoundAsked: Boolean
        get() = p.getBoolean("card_sound_asked", false)
        set(v) = p.edit().putBoolean("card_sound_asked", v).apply()

    /** the capture card's sound played on the phone (CardAudio) */
    var cardSound: Boolean
        get() = p.getBoolean("card_sound", true)
        set(v) = p.edit().putBoolean("card_sound", v).apply()

    // ---- the live translations full screen (LiveFull)

    /** the translations' text size there, in sp */
    var liveTextSize: Float
        get() = p.getFloat("live_text_size", 30f)
        set(v) = p.edit().putFloat("live_text_size", v).apply()

    /** the English line shown above each translation there */
    var liveEnglish: Boolean
        get() = p.getBoolean("live_english", true)
        set(v) = p.edit().putBoolean("live_english", v).apply()

    /** "auto" (turns with the phone), "portrait" or "landscape" */
    var liveRotation: String
        get() = p.getString("live_rotation", "auto") ?: "auto"
        set(v) = p.edit().putString("live_rotation", v).apply()
}
