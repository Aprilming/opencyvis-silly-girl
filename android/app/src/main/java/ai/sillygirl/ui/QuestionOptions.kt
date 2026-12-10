package ai.sillygirl.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.view.View
import androidx.core.content.ContextCompat
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import ai.sillygirl.R

/**
 * Renders the optional tappable answers attached to an `ask_user` question.
 *
 * The user can always type a free-form answer in the composer, so these are
 * shortcuts, not a closed list. They are intentionally minimal outlined pills
 * to match the iOS-style grouped-list language used across the home screen.
 */
object QuestionOptions {

    private const val MAX_OPTIONS = 5

    fun render(container: ChipGroup, options: List<String>, onSelect: (String) -> Unit) {
        container.removeAllViews()
        val cleaned = options
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_OPTIONS)
        if (cleaned.isEmpty()) {
            container.visibility = View.GONE
            return
        }

        container.visibility = View.VISIBLE
        val context = container.context
        val density = context.resources.displayMetrics.density
        val textColor = ContextCompat.getColor(context, R.color.home_primary)
        val strokeColor = ColorStateList.valueOf(
            ContextCompat.getColor(context, R.color.surface_overlay_20)
        )

        cleaned.forEach { option ->
            val chip = Chip(context).apply {
                id = View.generateViewId()
                text = option
                isCheckable = false
                isClickable = true
                isFocusable = true
                setTextColor(textColor)
                textSize = 14f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                chipBackgroundColor = ColorStateList.valueOf(Color.TRANSPARENT)
                chipStrokeColor = strokeColor
                chipStrokeWidth = density
                chipCornerRadius = 20f * density
                chipMinHeight = 40f * density
                textStartPadding = 14f * density
                textEndPadding = 14f * density
                setOnClickListener { onSelect(option) }
            }
            container.addView(chip)
        }
    }
}
