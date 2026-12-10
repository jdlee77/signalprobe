package gov.oregon.odem.signalprobe

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * The "Success" banner shown when the TAK setup works end to end: a test point reached the server and
 * was added to the mission. The banner pops in and a short burst of confetti in the coverage colors
 * falls behind it. Android's "remove animations" setting turns both off (ValueAnimator follows it).
 */
object Celebration {
    private val COLORS = listOf(Band.GREEN.hex, Band.YELLOW.hex, Band.ORANGE.hex, Band.RED.hex, Band.PURPLE.hex, MapStyle.SATELLITE_HEX)
        .map { Color.parseColor(it) }

    /** The banner with [subtitle] under it and [details] below, with confetti on top. */
    fun view(ctx: Context, subtitle: String, details: String): View {
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val banner = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(18), dp(16), dp(16))
            background = GradientDrawable().apply { setColor(Color.parseColor(Band.GREEN.hex)); cornerRadius = 16 * d }
            addView(TextView(ctx).apply {
                text = "✓  Success"; textSize = 30f; setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.WHITE); gravity = Gravity.CENTER
            })
            addView(TextView(ctx).apply {
                text = subtitle; textSize = 15f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, 0)
            })
            contentDescription = "Success. $subtitle"
        }
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(4))
            addView(banner)
            addView(TextView(ctx).apply { text = details; textSize = 14f; setPadding(0, dp(14), 0, 0); setLineSpacing(0f, 1.1f) })
        }
        val confetti = Confetti(ctx)
        val root = FrameLayout(ctx).apply {
            addView(body)
            addView(confetti, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        // Pop the banner in, then burst the confetti from its middle.
        banner.scaleX = 0.6f; banner.scaleY = 0.6f; banner.alpha = 0f
        banner.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(450).setInterpolator(OvershootInterpolator(2.2f))
            .withStartAction { root.post { confetti.burst(banner.x + banner.width / 2f, banner.y + banner.height / 2f) } }
            .start()
        return root
    }

    /** Pieces of confetti thrown up and out, falling and spinning, fading at the end. Draws nothing once done. */
    private class Confetti(ctx: Context) : View(ctx) {
        private class Piece(var x: Float, var y: Float, val vx: Float, var vy: Float, val color: Int, val size: Float, var angle: Float, val spin: Float, val round: Boolean)
        private val pieces = mutableListOf<Piece>()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var t = 0f
        private val d = ctx.resources.displayMetrics.density

        init { isClickable = false; isFocusable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        fun burst(cx: Float, cy: Float) {
            pieces.clear()
            repeat(70) {
                val a = Random.nextDouble(Math.PI * 1.05, Math.PI * 1.95)   // mostly upward
                val speed = Random.nextDouble(260.0, 620.0).toFloat() * d
                pieces += Piece(cx, cy, (cos(a) * speed).toFloat(), (sin(a) * speed).toFloat(), COLORS.random(),
                    Random.nextDouble(4.0, 8.0).toFloat() * d, Random.nextFloat() * 360, Random.nextDouble(-540.0, 540.0).toFloat(), Random.nextBoolean())
            }
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1800
                interpolator = DecelerateInterpolator(0.6f)
                var last = 0f
                addUpdateListener {
                    val now = it.animatedValue as Float
                    step((now - last) * duration / 1000f); last = now; t = now
                    invalidate()
                }
                doOnEndClear(this)
                start()
            }
        }

        private fun doOnEndClear(a: ValueAnimator) = a.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) { pieces.clear(); invalidate() }
        })

        private fun step(dt: Float) {
            val g = 900f * d
            for (p in pieces) {
                p.vy += g * dt
                p.x += p.vx * dt * 0.6f
                p.y += p.vy * dt
                p.angle += p.spin * dt
            }
        }

        override fun onDraw(canvas: Canvas) {
            if (pieces.isEmpty()) return
            val alpha = if (t < 0.7f) 255 else (255 * (1 - (t - 0.7f) / 0.3f)).toInt().coerceIn(0, 255)
            for (p in pieces) {
                paint.color = p.color; paint.alpha = alpha
                canvas.save()
                canvas.rotate(p.angle, p.x, p.y)
                if (p.round) canvas.drawCircle(p.x, p.y, p.size / 2, paint)
                else canvas.drawRect(p.x - p.size / 2, p.y - p.size / 4, p.x + p.size / 2, p.y + p.size / 4, paint)
                canvas.restore()
            }
        }
    }
}
