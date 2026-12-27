package com.james.ytbrowser

import android.animation.ObjectAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/**
 * The screen shown while Streamline starts: the app icon, a progress bar, what it's doing now,
 * any update notices, and a message with a Retry button if something goes wrong.
 * Built in code and sized up on a TV so it reads from the sofa.
 */
class LoadingScreen(context: Context, private val tv: Boolean, onRetry: () -> Unit) : FrameLayout(context) {

    companion object {
        private const val BACKGROUND = 0xFF0F0F12.toInt()
        private const val ACCENT = 0xFFFF4E45.toInt()
        private const val TEXT = 0xFFF1F1F1.toInt()
        private const val DIM = 0xFFAAAAAA.toInt()
        private const val UPDATE = 0xFF8AB4F8.toInt()
        private const val WARNING = 0xFFFDD663.toInt()
        private const val ERROR = 0xFFF28B82.toInt()
    }

    private val scale = if (tv) 1.35f else 1f
    private val progress: ProgressBar
    private val step: TextView
    private val notices: LinearLayout
    private val errorTitle: TextView
    private val errorDetail: TextView
    private val retry: Button
    private var shown = 0          // progress shown, out of 1000
    var hasError = false
        private set
    val noticeCount get() = notices.childCount

    init {
        setBackgroundColor(BACKGROUND)
        isClickable = true            // the page underneath doesn't get taps while this is up
        isFocusable = true

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        addView(column, LayoutParams(dp(if (tv) 560 else 300), LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        column.addView(ImageView(context).apply {
            setImageResource(R.mipmap.ic_launcher)
            contentDescription = context.getString(R.string.app_name)
        }, LinearLayout.LayoutParams(dp(72), dp(72)))

        column.addView(text(context.getString(R.string.app_name), 24f, TEXT, bold = true).apply {
            setPadding(0, dp(12), 0, dp(20))
        })

        progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(ACCENT)
            progressBackgroundTintList = ColorStateList.valueOf(0xFF3A3A40.toInt())
        }
        column.addView(progress, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(6)))

        step = text("Starting", 14f, DIM).apply { setPadding(0, dp(12), 0, 0) }
        column.addView(step)

        notices = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(16), 0, 0)
        }
        column.addView(notices, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        errorTitle = text("", 17f, ERROR, bold = true).apply { visibility = View.GONE; setPadding(0, dp(20), 0, 0) }
        errorDetail = text("", 14f, DIM).apply { visibility = View.GONE; setPadding(0, dp(6), 0, 0) }
        column.addView(errorTitle)
        column.addView(errorDetail)

        retry = Button(context).apply {
            text = "Try again"
            isAllCaps = false
            setTextColor(Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f * scale)
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
                    intArrayOf(Color.WHITE, 0xFFDDDDDD.toInt())
                ))
            }
            setPadding(dp(28), 0, dp(28), 0)
            visibility = View.GONE
            setOnClickListener { onRetry() }
        }
        column.addView(retry, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(44)).apply {
            topMargin = dp(20)
        })
    }

    /** Moves the bar forward (never back, except after Retry) to [value] out of 100. */
    fun setProgress(value: Int) {
        val target = (value.coerceIn(0, 100) * 10)
        if (target <= shown) return
        shown = target
        ObjectAnimator.ofInt(progress, "progress", progress.progress, target).apply {
            duration = 300
            interpolator = DecelerateInterpolator()
            start()
        }
    }

    fun setStep(text: String) {
        step.text = text
    }

    fun addNotice(kind: Gecko.Status, text: String) {
        val (icon, colour) = when (kind) {
            Gecko.Status.UPDATE -> "↻" to UPDATE
            else -> "⚠" to WARNING
        }
        // The same notice can arrive twice (replayed after the screen is rebuilt); show it once
        for (i in 0 until notices.childCount) if ((notices.getChildAt(i) as TextView).tag == text) return
        notices.addView(text("$icon  $text", 13f, colour).apply {
            tag = text
            gravity = Gravity.START
            setPadding(0, dp(4), 0, dp(4))
        })
    }

    fun showError(title: String, detail: String) {
        hasError = true
        errorTitle.text = title
        errorDetail.text = detail
        errorTitle.visibility = View.VISIBLE
        errorDetail.visibility = View.VISIBLE
        retry.visibility = View.VISIBLE
        progress.progressTintList = ColorStateList.valueOf(ERROR)
        retry.requestFocus()
    }

    /** Back to loading after Retry. */
    fun clearError(restartAt: Int) {
        hasError = false
        errorTitle.visibility = View.GONE
        errorDetail.visibility = View.GONE
        retry.visibility = View.GONE
        progress.progressTintList = ColorStateList.valueOf(ACCENT)
        shown = restartAt * 10
        progress.progress = shown
    }

    /** Fades out and removes itself. */
    fun dismiss() {
        animate().alpha(0f).setDuration(250).withEndAction {
            (parent as? android.view.ViewGroup)?.removeView(this)
        }.start()
    }

    private fun text(value: String, sp: Float, colour: Int, bold: Boolean = false) = TextView(context).apply {
        text = value
        setTextColor(colour)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * scale)
        gravity = Gravity.CENTER_HORIZONTAL
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun dp(value: Int) = (value * scale * resources.displayMetrics.density).toInt()
}
