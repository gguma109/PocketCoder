package com.pocketcoder.remote

import android.content.Context
import android.view.View
import android.view.ViewGroup

/**
 * The video is a sibling of the controls, never a child of a scrolling page.
 *
 * Portrait: the picture takes exactly the height it needs and the control deck gets everything below it.
 * Landscape: thumb rails stand on both sides; the deck (text input) replaces them only while typing.
 */
class RemoteWorkspace(
    context: Context,
    private val remote: RemoteScreenView,
    private val deck: View,
    private val overlay: View,
    private val leftRail: View? = null,
    private val rightRail: View? = null
) : ViewGroup(context) {
    private val rails = listOfNotNull(leftRail, rightRail)
    var typing = false
        set(value) { field = value; update() }
    var expanded = false
        set(value) { field = value; update() }

    init {
        addView(remote); addView(deck); rails.forEach { addView(it) }; addView(overlay)
        clipChildren = true
        update()
    }
    private fun update() {
        val railsShown = rails.isNotEmpty() && !typing && !expanded
        rails.forEach { it.visibility = if (railsShown) VISIBLE else GONE }
        deck.visibility = if (expanded || rails.isNotEmpty() && !typing) GONE else VISIBLE
        requestLayout()
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    private fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size.coerceAtLeast(0), MeasureSpec.EXACTLY)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        var videoWidth = w
        var videoHeight = h
        if (rails.any { it.visibility == VISIBLE }) {
            // Space the picture cannot use goes to the thumbs.
            val rail = ((w - h * remote.contentAspect) / 2).toInt().coerceIn(dp(76), dp(100))
            videoWidth = w - rail * rails.size
            rails.forEach { it.measure(exactly(rail), exactly(h)) }
        } else if (deck.visibility == VISIBLE) {
            if (typing || rails.isNotEmpty()) {
                deck.measure(exactly(w), MeasureSpec.makeMeasureSpec(h * 3 / 4, MeasureSpec.AT_MOST))
                videoHeight = h - deck.measuredHeight
            } else {
                val natural = (w / remote.contentAspect).toInt()
                // Keep a usable pad under tall pictures, and do not stretch the deck on big tablets.
                videoHeight = maxOf(minOf(natural, h - dp(350)), h - dp(620), minOf(h / 3, natural))
                deck.measure(exactly(w), exactly(h - videoHeight))
            }
        }
        remote.measure(exactly(videoWidth), exactly(videoHeight))
        overlay.measure(exactly(videoWidth), exactly(videoHeight))
        setMeasuredDimension(w, h)
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val left = leftRail?.takeIf { it.visibility == VISIBLE }?.measuredWidth ?: 0
        val right = left + remote.measuredWidth
        remote.layout(left, 0, right, remote.measuredHeight)
        overlay.layout(left, 0, right, remote.measuredHeight)
        if (deck.visibility == VISIBLE) deck.layout(0, remote.measuredHeight, width, height)
        leftRail?.takeIf { it.visibility == VISIBLE }?.layout(0, 0, left, height)
        rightRail?.takeIf { it.visibility == VISIBLE }?.layout(right, 0, width, height)
    }
}
