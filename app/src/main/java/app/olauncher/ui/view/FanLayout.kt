package app.olauncher.ui.view

import android.content.Context
import android.util.AttributeSet
import android.widget.LinearLayout
import app.olauncher.R
import kotlin.math.cos
import kotlin.math.sin

/**
 * Lays its visible children out as a fan of spokes around a pivot near the lower-right
 * corner, so a right thumb can sweep the arc and reach every item at the same extension.
 *
 * Each child lies along a ray from the pivot; the child's *right end* (in its own
 * unrotated frame) sits on an arc of radius [R.fan_radius] from the pivot, and the text
 * reads toward the pivot: horizontal at 180 degrees, top-to-bottom at 90 degrees.
 * Children are ordered by rendered width (longest at the top of the fan, shortest at
 * the bottom) so that labels pack without overlapping. Angles are spread evenly over
 * [R.fan_start_angle] .. [R.fan_end_angle] (degrees, standard trig convention,
 * second quadrant).
 *
 * Extends LinearLayout only so it can drop into the existing layout in place of the
 * vertical stack; the stack that LinearLayout produces is then translated away.
 */
class FanLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {

    private val radius = context.resources.getDimension(R.dimen.fan_radius)
    private val pivotInsetRight = context.resources.getDimension(R.dimen.fan_pivot_inset_right)
    private val pivotInsetBottom = context.resources.getDimension(R.dimen.fan_pivot_inset_bottom)
    private val startAngle = context.resources.getInteger(R.integer.fan_start_angle).toFloat()
    private val endAngle = context.resources.getInteger(R.integer.fan_end_angle).toFloat()

    init {
        // Children are placed outside the normal flow; don't let the stack clip them.
        clipChildren = false
        clipToPadding = false
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        applyFan()
    }

    private fun applyFan() {
        val visible = (0 until childCount).map(::getChildAt).filter { it.visibility == VISIBLE }
        if (visible.isEmpty()) return

        // Longest label -> end angle (top of the fan); shortest -> start angle (bottom).
        val sorted = visible.sortedByDescending { it.width }
        val span = (startAngle - endAngle) / (sorted.size - 1).coerceAtLeast(1)
        val pivotX = width - pivotInsetRight
        val pivotY = height - pivotInsetBottom

        sorted.forEachIndexed { index, child ->
            val theta = Math.toRadians((endAngle + index * span).toDouble())
            // Right-end midpoint of the child's unrotated frame, on the arc.
            val endX = pivotX + radius * cos(theta)
            val endY = pivotY - radius * sin(theta)

            child.pivotX = child.width.toFloat()
            child.pivotY = child.height / 2f
            child.rotation = (180.0 - Math.toDegrees(theta)).toFloat() // 0 at 180deg, +90 (CW) at 90deg
            child.translationX = (endX - child.width - child.left).toFloat()
            child.translationY = (endY - child.height / 2f - child.top).toFloat()
        }
    }
}
