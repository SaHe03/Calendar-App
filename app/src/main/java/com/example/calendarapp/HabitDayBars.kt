package com.example.calendarapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible

class HabitDayBars(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val completedColor = ContextCompat.getColor(context, R.color.habit_Tag_Color)
    private val skippedColor = ContextCompat.getColor(context, R.color.black)
    private val predictedColor = ContextCompat.getColor(context, R.color.habit_predicted)
    private var statuses = emptyList<HabitStatus>()

    fun show(statuses: List<HabitStatus>) {
        this.statuses = statuses
        isVisible = statuses.isNotEmpty()
        contentDescription = if (statuses.isEmpty()) null else context.getString(
            R.string.habit_day_counts,
            statuses.count { it == HabitStatus.COMPLETE },
            statuses.count { it == HabitStatus.SKIPPED },
            statuses.count { it == HabitStatus.UNRECORDED },
        )
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (statuses.isEmpty()) return
        val density = resources.displayMetrics.density
        // Stack a few bars, then use multiple columns to keep bars individually visible.
        val rows = minOf(statuses.size, 3)
        val columns = (statuses.size + rows - 1) / rows
        val rowHeight = minOf(8 * density, height.toFloat() / rows)
        val columnWidth = width.toFloat() / columns
        val gap = minOf(density, rowHeight / 4, columnWidth / 4)
        val offsetY = height - rows * rowHeight
        statuses.forEachIndexed { index, status ->
            paint.color = when (status) {
                HabitStatus.COMPLETE -> completedColor
                HabitStatus.SKIPPED -> skippedColor
                HabitStatus.UNRECORDED -> predictedColor
            }
            val x = (index % columns) * columnWidth
            val y = offsetY + (index / columns) * rowHeight
            canvas.drawRoundRect(x + gap, y + gap, x + columnWidth - gap, y + rowHeight - gap, gap, gap, paint)
        }
    }
}
