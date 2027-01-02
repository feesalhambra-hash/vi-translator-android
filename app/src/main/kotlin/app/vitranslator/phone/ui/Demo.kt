package app.vitranslator.phone.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.random.Random

/**
 * The demo: a game-like picture with the English lines drawn on it, and the Arabic each line becomes.
 * The pills are drawn by [PreviewView] exactly as they are over a real stream, so the app's buttons
 * (the border, the colours, the fill, the opacity) can be shown without a console.
 */
class Demo {

    /** one read: the spoken line and the objective at the corner, in both languages */
    data class Scene(val en: String, val ar: String, val hud: String, val hudAr: String)

    /** a line's place in the picture, as fractions of it (the same shape as a read block) */
    private data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    /** the line's glyph box: the height the pill takes, so the Arabic reads the English's own size */
    private fun glyphBox(text: String, baseline: Float, size: Float, leftPx: Float, padX: Float): Box {
        paint.textSize = size
        val w = paint.measureText(text)
        return Box(
            leftPx / W,
            (baseline + paint.ascent()) / H,
            (leftPx + w + padX) / W,
            (baseline + paint.descent()) / H,
        )
    }

    private fun dialogue(scene: Scene): Box {
        val size = H * DIALOGUE
        return glyphBox(scene.en, H * 0.865f, size, (W - paint.sizeOf(scene.en, size)) / 2, 0f)
    }

    private fun objective(scene: Scene): Box {
        val size = H * OBJECTIVE
        return glyphBox(scene.hud, H * 0.125f, size, W * 0.06f, 0f)
    }

    private fun Paint.sizeOf(text: String, size: Float): Float {
        textSize = size
        return measureText(text)
    }

    /** The picture as the game would show it: the scene's English text, drawn at the boxes above. */
    fun picture(index: Int): Bitmap {
        val scene = scenes[index % scenes.size]
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawPaint(Paint().apply {
            shader = LinearGradient(0f, 0f, W * 0.4f, H.toFloat(), Color.rgb(30, 44, 66), Color.rgb(10, 13, 18), Shader.TileMode.CLAMP)
        })
        // (a skyline, so the picture reads as a game and not as a blank canvas)
        val rnd = Random(7)
        var x = -W * 0.02f
        while (x < W) {
            val w = rnd.nextInt((W * 0.02f).toInt(), (W * 0.05f).toInt()).toFloat()
            val h = rnd.nextInt((H * 0.10f).toInt(), (H * 0.24f).toInt()).toFloat()
            c.drawRect(x, H * 0.34f - h, x + w, H * 0.34f, Paint().apply { color = Color.rgb(22, 32, 44) })
            var wy = H * 0.34f - h + H * 0.02f
            while (wy < H * 0.33f) {
                var wx = x + w * 0.18f
                while (wx < x + w * 0.8f) {
                    if (rnd.nextFloat() > 0.45f) {
                        c.drawRect(wx, wy, wx + W * 0.004f, wy + H * 0.012f, Paint().apply { color = Color.rgb(52, 84, 116) })
                    }
                    wx += W * 0.010f
                }
                wy += H * 0.026f
            }
            x += w + W * 0.006f
        }
        c.drawRect(0f, H * 0.34f, W.toFloat(), H.toFloat(), Paint().apply { color = Color.rgb(15, 18, 24) })
        val lane = Paint().apply { color = Color.rgb(46, 55, 68) }
        var dx = -W * 0.02f
        while (dx < W) {
            c.drawRect(dx, H * 0.62f, dx + W * 0.035f, H * 0.62f + H * 0.006f, lane)
            dx += W * 0.075f
        }
        // (the two lines the game itself draws: the objective and the spoken line)
        val text = Paint(paint).apply {
            color = Color.rgb(236, 241, 248)
            isAntiAlias = true
            setShadowLayer(H * 0.006f, 0f, H * 0.002f, Color.BLACK)
        }
        text.textSize = H * OBJECTIVE
        c.drawText(scene.hud, W * 0.06f, H * 0.125f, text)
        text.textSize = H * DIALOGUE
        c.drawText(scene.en, W / 2f - text.measureText(scene.en) / 2, H * 0.865f, text)
        return bmp
    }

    /** The pills for that picture: the spoken line, and the objective as a line that is not spoken. */
    fun labels(index: Int): List<PreviewView.TranslationLabel> {
        val scene = scenes[index % scenes.size]
        val d = dialogue(scene)
        val o = objective(scene)
        return listOf(
            PreviewView.TranslationLabel(scene.ar, d.left, d.top, d.right, d.bottom, subtitle = true),
            PreviewView.TranslationLabel(scene.hudAr, o.left, o.top, o.right, o.bottom, subtitle = false),
        )
    }

    companion object {
        const val ASPECT = 16f / 9f
        private const val W = 1920
        private const val H = 1080
        private const val DIALOGUE = 0.032f
        private const val OBJECTIVE = 0.024f

        /** The lines the demo plays, one scene after another. */
        val scenes: List<Scene> = listOf(
            Scene("I was wondering when you'd show up.", "كنت أتساءل متى ستظهر.", "Objective: find the stolen car", "المهمة: اعثر على السيارة المسروقة"),
            Scene("The engine's still warm. He can't be far.", "المحرك لا يزال دافئاً. لا يمكن أن يكون بعيداً.", "Objective: follow the tracks", "المهمة: اتبع الآثار"),
            Scene("They're here. Stay close and keep quiet.", "هم هنا. ابق قريباً والتزم الهدوء.", "Press X to hide", "اضغط X للاختباء"),
        )

        val count: Int get() = scenes.size
    }
}
