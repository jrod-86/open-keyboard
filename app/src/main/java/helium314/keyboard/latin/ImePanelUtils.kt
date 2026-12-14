// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.util.TypedValue
import android.widget.FrameLayout

/**
 * Shared plumbing for the keyboard's own overlay panels (Fancy text, "This app", My info):
 * finding the running keyboard behind wrapped contexts, dp conversion, and a panel root
 * that takes the full width but collapses to zero height when not measured with an exact height.
 */

/** Unwraps ContextWrapper layers to find the running LatinIME, or null when there is none. */
internal fun findIme(context: Context): LatinIME? {
    var c: Context? = context
    while (c is ContextWrapper && c !is LatinIME) c = c.baseContext
    return c as? LatinIME
}

/** Converts [v] density-independent pixels to pixels on this device (truncated to Int, as before). */
internal fun dp(ctx: Context, v: Int): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

/** Panel root: full width, but zero height unless it is measured with an exact height spec. */
@SuppressLint("ViewConstructor")
internal class CollapsingPanelRoot(context: Context) : FrameLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY)
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), 0)
        else super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}