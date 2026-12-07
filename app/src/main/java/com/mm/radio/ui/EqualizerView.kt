package com.mm.radio.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import kotlin.random.Random

/**
 * 正在播放的声波动画：4 根小竖条，缓慢平滑地起伏。
 * 用户反馈 1.0.0 的跳动太快（450ms 一跳且每帧全随机），1.0.1 改慢：
 * 每个周期 1000ms，竖条从当前高度平滑插值到新的随机目标高度（加速-减速插值），
 * 不再逐帧乱跳，动作从容。
 */
class EqualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E63946")
        style = Paint.Style.FILL
    }
    private val barCount = 4
    private val heights = FloatArray(barCount) { 0.4f }
    private val startHeights = FloatArray(barCount) { 0.4f }
    private val targetHeights = FloatArray(barCount) { 0.4f }
    private var animator: ValueAnimator? = null

    private fun pickTargets() {
        for (i in targetHeights.indices) {
            // 目标高度 0.3~0.95，起伏幅度适中，不贴底也不冲顶
            targetHeights[i] = 0.3f + Random.nextFloat() * 0.65f
        }
    }

    fun setAnimating(animating: Boolean) {
        if (animating) {
            if (animator == null) {
                pickTargets()
                animator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 1000 // 一个起伏周期 1 秒（原来 450ms）
                    repeatCount = ValueAnimator.INFINITE
                    repeatMode = ValueAnimator.RESTART
                    interpolator = AccelerateDecelerateInterpolator()
                    addUpdateListener { anim ->
                        val f = anim.animatedValue as Float
                        for (i in heights.indices) {
                            heights[i] = startHeights[i] + (targetHeights[i] - startHeights[i]) * f
                        }
                        invalidate()
                    }
                    addListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationRepeat(animation: android.animation.Animator) {
                            // 上一周期结束：把当前高度记为起点，再抽一组新目标
                            for (i in heights.indices) startHeights[i] = heights[i]
                            pickTargets()
                        }
                    })
                    start()
                }
            }
        } else {
            animator?.cancel()
            animator = null
            for (i in heights.indices) heights[i] = 0.4f
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val gap = 2f * resources.displayMetrics.density
        val barW = (w - gap * (barCount - 1)) / barCount
        for (i in 0 until barCount) {
            val bh = h * heights[i]
            val left = i * (barW + gap)
            val top = h - bh
            canvas.drawRoundRect(left, top, left + barW, h, 2f, 2f, paint)
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }
}
