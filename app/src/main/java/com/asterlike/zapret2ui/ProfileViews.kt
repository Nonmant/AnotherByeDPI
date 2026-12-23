package com.asterlike.zapret2ui

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import kotlin.math.roundToInt

internal open class ProfileViews(val activity: MainActivity) {
    val ink = Color.rgb(16, 23, 33)
    val sub = Color.rgb(80, 96, 113)
    val blue = Color.rgb(0, 104, 171)
    val sky = Color.rgb(226, 243, 255)
    val yellow = Color.rgb(255, 227, 24)
    val paper = Color.rgb(244, 248, 252)
    val full = ViewGroup.LayoutParams.MATCH_PARENT
    val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
    val narrow get() = activity.resources.configuration.screenWidthDp <= 375

    fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()

    fun shape(color: Int, radius: Int = 20, border: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (border != null) setStroke(dp(1), border)
    }

    fun View.press(action: () -> Unit) {
        foreground = RippleDrawable(ColorStateList.valueOf(0x190068AB), null, shape(Color.WHITE, 10))
        isFocusable = true
        setOnClickListener { action() }
    }

    fun text(value: CharSequence, size: Int = 15, color: Int = ink, bold: Boolean = false) =
        TextView(activity).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
        }

    fun icon(res: Int, color: Int, size: Int = 22, box: Int = size) = ImageView(activity).apply {
        setImageResource(res)
        setColorFilter(color)
        val inset = dp(box - size) / 2
        setPadding(inset, inset, inset, inset)
        layoutParams = LinearLayout.LayoutParams(dp(box), dp(box))
    }

    fun control(res: Int, label: String, action: () -> Unit) = icon(res, blue, 22, 46).apply {
        contentDescription = label
        tooltipText = label
        press(action)
    }

    fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    fun row() = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
    fun LinearLayout.fill(view: View) = addView(view, LinearLayout.LayoutParams(0, wrap, 1f))
    fun LinearLayout.gap(height: Int) = addView(Space(activity), full, dp(height))
    fun LinearLayout.divider() = addView(View(activity).apply { setBackgroundColor(0xffe6edf2.toInt()) }, full, dp(1))

    fun LinearLayout.card() = column().also {
        it.background = shape(Color.WHITE)
        it.clipToOutline = true
        addView(it, full, wrap)
    }

    fun LinearLayout.label(title: String) {
        gap(18)
        addView(text(title, 14, blue, true))
        gap(9)
    }

    fun LinearLayout.note(message: String) {
        gap(16)
        addView(text(message, 14, sub).apply {
            background = shape(sky, 16)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setLineSpacing(0f, 1.15f)
        }, full, wrap)
    }

    fun button(title: String, primary: Boolean = false, symbol: Int? = null, action: () -> Unit) =
        text(title, 15, if (primary) ink else blue, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            if (symbol != null) {
                val glyph = activity.getDrawable(symbol)!!.mutate()
                glyph.setTint(currentTextColor)
                glyph.setBounds(0, 0, dp(20), dp(20))
                setCompoundDrawablesRelative(glyph, null, null, null)
                compoundDrawablePadding = dp(6)
            }
            if (primary) background = shape(yellow, 28)
            press(action)
        }

    fun labels(title: String, caption: String, small: Boolean = false) = column().apply {
        setPadding(dp(if (narrow) 8 else 12), dp(6), dp(4), dp(6))
        addView(text(title, if (small) 14 else 16, ink, true))
        gap(3)
        addView(text(caption, if (small) 12 else 13, sub))
    }

    fun profileIcon(id: String): ImageView {
        val size = if (narrow) 35 else 42
        val path = activity.store.iconPath(id)
        if (path == null) return icon(R.drawable.ic_sliders, ink, 21, size).apply {
            background = shape(0xfffff5be.toInt(), 12)
        }
        return ImageView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
            activity.assets.open(path).use { setImageBitmap(android.graphics.BitmapFactory.decodeStream(it)) }
        }
    }

    fun content(): LinearLayout {
        val scroll = ScrollView(activity).apply { setBackgroundColor(paper) }
        val stack = column()
        val pad = dp(if (narrow) 12 else 18)
        stack.setPadding(pad, dp(6), pad, dp(24))
        scroll.addView(stack, full, wrap)
        activity.setContentView(scroll)
        return stack
    }

    fun page(title: String, back: () -> Unit, save: (() -> Unit)? = null): LinearLayout {
        val stack = content()
        activity.back = back
        stack.addView(row().apply {
            addView(control(R.drawable.ic_back, "Back", back))
            fill(text(title, 20, ink, true))
            if (save != null) addView(button("Save", action = save))
        })
        stack.gap(12)
        return stack
    }

    fun sheet(title: String, build: LinearLayout.(android.app.Dialog) -> Unit) {
        val dialog = android.app.Dialog(activity)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val body = column().apply {
            setPadding(dp(22), dp(23), dp(22), dp(22))
            addView(text(title, 20, ink, true))
            gap(14)
            build(dialog)
        }
        dialog.setContentView(ScrollView(activity).apply { addView(body) })
        dialog.window!!.apply {
            setGravity(Gravity.BOTTOM)
            setBackgroundDrawable(shape(Color.WHITE, 24))
            setLayout(full, wrap)
        }
        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    fun message(value: String) = Toast.makeText(activity, value, Toast.LENGTH_SHORT).show()
}
