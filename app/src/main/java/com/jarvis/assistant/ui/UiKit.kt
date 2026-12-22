package com.jarvis.assistant.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.jarvis.assistant.R

/** A selectable cyan chip, tagged with [tag] so the selection can be read back. */
fun ChipGroup.addChoice(label: String, tag: String): Chip = Chip(context).apply {
    text = label
    this.tag = tag
    id = View.generateViewId()
    isCheckable = true
    isCheckedIconVisible = false
    val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
    chipBackgroundColor = ColorStateList(states, intArrayOf(context.color(R.color.accent), context.color(R.color.surface_high)))
    setTextColor(ColorStateList(states, intArrayOf(context.color(R.color.on_accent), context.color(R.color.text))))
    chipStrokeColor = ColorStateList(states, intArrayOf(context.color(R.color.accent), context.color(R.color.stroke)))
    chipStrokeWidth = resources.displayMetrics.density
    this@addChoice.addView(this)
}

fun ChipGroup.select(tag: String) {
    for (i in 0 until childCount) (getChildAt(i) as Chip).let { it.isChecked = it.tag == tag }
}

val ChipGroup.selectedTag: String?
    get() = (0 until childCount).map { getChildAt(it) as Chip }.firstOrNull { it.isChecked }?.tag as? String

fun Context.color(id: Int) = ContextCompat.getColor(this, id)


/** Subtle iOS-like glass press: compress, soften the edge and spring back on release. */
@SuppressLint("ClickableViewAccessibility") // Visual-only feedback; false leaves click dispatch to the View.
fun View.applyGlassPressFeedback() {
    val restingElevation = elevation
    setOnTouchListener { target, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                target.animate().cancel()
                target.animate().scaleX(0.975f).scaleY(0.975f).alpha(0.94f)
                    .setDuration(110).start()
                target.elevation = restingElevation * 0.55f
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    target.setRenderEffect(RenderEffect.createBlurEffect(1.35f, 1.35f, Shader.TileMode.CLAMP))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) target.setRenderEffect(null)
                target.animate().cancel()
                target.animate().scaleX(1f).scaleY(1f).alpha(1f)
                    .setDuration(230)
                    .setInterpolator(android.view.animation.OvershootInterpolator(0.65f))
                    .start()
                target.elevation = restingElevation
            }
        }
        false
    }
}


/** Apply the same press treatment to Material and platform buttons inside a screen. */
fun View.applyGlassPressFeedbackToButtons() {
    if (this is com.google.android.material.button.MaterialButton || this is android.widget.Button) {
        applyGlassPressFeedback()
    }
    if (this is android.view.ViewGroup) {
        for (index in 0 until childCount) getChildAt(index).applyGlassPressFeedbackToButtons()
    }
}
