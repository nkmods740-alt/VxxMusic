package com.example.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.example.R

/**
 * Custom cyber-terminal themed UI dialog factory replacing all plain system AlertDialogs.
 * Honors Light (#FFFFFF) and Night (#252525) themes with #85FF85 neon accents.
 */
object VxxDialog {

    private fun newDialog(context: Context): Dialog {
        val dialog = Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        val owner = (findActivity(context) as? LifecycleOwner) ?: (context as? LifecycleOwner)
        if (owner != null) {
            lateinit var observer: LifecycleEventObserver
            observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_DESTROY) {
                    owner.lifecycle.removeObserver(observer)
                    dismissSafely(dialog)
                }
            }
            owner.lifecycle.addObserver(observer)
            dialog.setOnDismissListener { owner.lifecycle.removeObserver(observer) }
        }
        return dialog
    }

    private fun dismissSafely(dialog: Dialog) {
        try {
            if (dialog.isShowing) dialog.dismiss()
        } catch (_: Exception) {
        }
    }

    private fun showAndSize(dialog: Dialog, context: Context) {
        val activity = findActivity(context)
        if (activity != null && (activity.isFinishing || activity.isDestroyed)) return
        try {
            dialog.show()
            val dm = context.resources.displayMetrics
            dialog.window?.setLayout(
                (dm.widthPixels * 0.90).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        } catch (_: Exception) {
        }
    }

    private fun findActivity(context: Context): Activity? {
        var ctx: Context? = context
        while (ctx is ContextWrapper) {
            if (ctx is Activity) return ctx
            ctx = ctx.baseContext
        }
        return null
    }

    fun showMessage(
        context: Context,
        title: String,
        message: String,
        positiveText: String = "OK",
        onPositive: (() -> Unit)? = null,
        neutralText: String? = null,
        onNeutral: (() -> Unit)? = null,
        negativeText: String? = null,
        onNegative: (() -> Unit)? = null,
        scrollable: Boolean = false
    ) {
        val dialog = newDialog(context)
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_vxx_cyber, null)
        dialog.setContentView(view)

        view.findViewById<TextView>(R.id.vxx_dialog_title).text = title
        val tvMsg = view.findViewById<TextView>(R.id.vxx_dialog_message)
        if (scrollable) {
            val scroll = view.findViewById<ScrollView>(R.id.vxx_dialog_scroll)
            val container = view.findViewById<LinearLayout>(R.id.vxx_dialog_list_container)
            scroll.visibility = View.VISIBLE
            scroll.layoutParams = scroll.layoutParams.apply {
                height = (context.resources.displayMetrics.heightPixels * 0.50).toInt()
            }
            val body = TextView(context).apply {
                text = message
                typeface = ResourcesCompat.getFont(context, R.font.jetbrains_mono)
                textSize = 12f
                setLineSpacing(4f, 1.1f)
                setTextColor(ContextCompat.getColor(context, R.color.vxx_text_primary))
                setPadding(dp(context, 4), dp(context, 4), dp(context, 4), dp(context, 8))
            }
            container.addView(body)
        } else {
            tvMsg.visibility = View.VISIBLE
            tvMsg.text = message
        }

        val btnPos = view.findViewById<TextView>(R.id.vxx_dialog_btn_positive)
        btnPos.visibility = View.VISIBLE
        btnPos.text = positiveText
        btnPos.setOnClickListener {
            dismissSafely(dialog)
            onPositive?.invoke()
        }

        if (neutralText != null) {
            val btnNeu = view.findViewById<TextView>(R.id.vxx_dialog_btn_neutral)
            btnNeu.visibility = View.VISIBLE
            btnNeu.text = neutralText
            btnNeu.setOnClickListener {
                dismissSafely(dialog)
                onNeutral?.invoke()
            }
        }

        if (negativeText != null) {
            val btnNeg = view.findViewById<TextView>(R.id.vxx_dialog_btn_negative)
            btnNeg.visibility = View.VISIBLE
            btnNeg.text = negativeText
            btnNeg.setOnClickListener {
                dismissSafely(dialog)
                onNegative?.invoke()
            }
        }

        showAndSize(dialog, context)
    }

    fun showInput(
        context: Context,
        title: String,
        message: String,
        initialValue: String,
        hint: String,
        positiveText: String = "SAVE",
        onSave: (String) -> Unit
    ) {
        val dialog = newDialog(context)
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_vxx_cyber, null)
        dialog.setContentView(view)

        view.findViewById<TextView>(R.id.vxx_dialog_title).text = title
        val tvMsg = view.findViewById<TextView>(R.id.vxx_dialog_message)
        tvMsg.visibility = View.VISIBLE
        tvMsg.text = message

        val input = view.findViewById<EditText>(R.id.vxx_dialog_input)
        input.visibility = View.VISIBLE
        input.hint = hint
        input.setText(initialValue)
        input.setSelection(initialValue.length)

        val btnNeg = view.findViewById<TextView>(R.id.vxx_dialog_btn_negative)
        btnNeg.visibility = View.VISIBLE
        btnNeg.text = "CANCEL"
        btnNeg.setOnClickListener { dismissSafely(dialog) }

        val btnPos = view.findViewById<TextView>(R.id.vxx_dialog_btn_positive)
        btnPos.visibility = View.VISIBLE
        btnPos.text = positiveText
        btnPos.setOnClickListener {
            dismissSafely(dialog)
            onSave(input.text?.toString().orEmpty().trim())
        }

        showAndSize(dialog, context)
    }

    fun showSingleChoice(
        context: Context,
        title: String,
        items: List<String>,
        selectedIndex: Int,
        onSelected: (Int) -> Unit
    ) {
        val dialog = newDialog(context)
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_vxx_cyber, null)
        dialog.setContentView(view)

        view.findViewById<TextView>(R.id.vxx_dialog_title).text = title
        val scroll = view.findViewById<ScrollView>(R.id.vxx_dialog_scroll)
        val container = view.findViewById<LinearLayout>(R.id.vxx_dialog_list_container)
        scroll.visibility = View.VISIBLE
        val maxH = (context.resources.displayMetrics.heightPixels * 0.56).toInt()
        if (items.size > 7) {
            scroll.layoutParams = scroll.layoutParams.apply { height = maxH }
        }

        val mono = ResourcesCompat.getFont(context, R.font.jetbrains_mono)
        items.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(context, 48)
                setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
                setBackgroundResource(if (selected) R.drawable.bg_outlined_neon else R.drawable.bg_terminal_box)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(context, 6) }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    dismissSafely(dialog)
                    onSelected(idx)
                }
            }
            val dot = TextView(context).apply {
                text = if (selected) "● " else "○ "
                typeface = mono
                textSize = 13f
                setTextColor(
                    ContextCompat.getColor(
                        context,
                        if (selected) R.color.vxx_accent_ink else R.color.vxx_text_secondary
                    )
                )
            }
            val tv = TextView(context).apply {
                text = label
                typeface = Typeface.create(mono, if (selected) Typeface.BOLD else Typeface.NORMAL)
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(context, R.color.vxx_text_primary))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(dot)
            row.addView(tv)
            container.addView(row)
        }

        val btnNeg = view.findViewById<TextView>(R.id.vxx_dialog_btn_negative)
        btnNeg.visibility = View.VISIBLE
        btnNeg.text = "CLOSE"
        btnNeg.setOnClickListener { dismissSafely(dialog) }

        showAndSize(dialog, context)
    }

    fun showMenu(
        context: Context,
        title: String,
        items: List<Pair<Int, String>>,
        onItemClick: (Int) -> Unit
    ) {
        val dialog = newDialog(context)
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_vxx_cyber, null)
        dialog.setContentView(view)

        view.findViewById<TextView>(R.id.vxx_dialog_title).text = title
        val scroll = view.findViewById<ScrollView>(R.id.vxx_dialog_scroll)
        val container = view.findViewById<LinearLayout>(R.id.vxx_dialog_list_container)
        scroll.visibility = View.VISIBLE
        scroll.layoutParams = scroll.layoutParams.apply {
            height = (context.resources.displayMetrics.heightPixels * 0.56).toInt()
        }

        val mono = ResourcesCompat.getFont(context, R.font.jetbrains_mono)
        items.forEachIndexed { idx, (iconRes, label) ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(context, 48)
                setPadding(dp(context, 12), dp(context, 10), dp(context, 10), dp(context, 10))
                setBackgroundResource(R.drawable.bg_terminal_box)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(context, 6) }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    dismissSafely(dialog)
                    onItemClick(idx)
                }
            }
            val icon = ImageView(context).apply {
                setImageResource(iconRes)
                contentDescription = null
                layoutParams = LinearLayout.LayoutParams(dp(context, 20), dp(context, 20)).apply {
                    marginEnd = dp(context, 10)
                }
            }
            val tv = TextView(context).apply {
                text = label
                typeface = mono
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.vxx_text_primary))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val chev = ImageView(context).apply {
                setImageResource(R.drawable.ic_chevron_right)
                contentDescription = null
                layoutParams = LinearLayout.LayoutParams(dp(context, 18), dp(context, 18))
            }
            row.addView(icon)
            row.addView(tv)
            row.addView(chev)
            container.addView(row)
        }

        val btnNeg = view.findViewById<TextView>(R.id.vxx_dialog_btn_negative)
        btnNeg.visibility = View.VISIBLE
        btnNeg.text = "CLOSE"
        btnNeg.setOnClickListener { dismissSafely(dialog) }

        showAndSize(dialog, context)
    }

    fun showPhotoDialog(
        context: Context,
        title: String,
        caption: String,
        bitmap: Bitmap,
        onDelete: (() -> Unit)? = null
    ) {
        val dialog = newDialog(context)
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_vxx_cyber, null)
        dialog.setContentView(view)

        view.findViewById<TextView>(R.id.vxx_dialog_title).text = title
        val tvMsg = view.findViewById<TextView>(R.id.vxx_dialog_message)
        tvMsg.visibility = View.VISIBLE
        tvMsg.text = caption

        val scroll = view.findViewById<ScrollView>(R.id.vxx_dialog_scroll)
        val container = view.findViewById<LinearLayout>(R.id.vxx_dialog_list_container)
        scroll.visibility = View.VISIBLE
        val iv = ImageView(context).apply {
            setImageBitmap(bitmap)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Captured security photo"
            setPadding(0, dp(context, 8), 0, dp(context, 4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        container.addView(iv)

        if (onDelete != null) {
            val btnNeg = view.findViewById<TextView>(R.id.vxx_dialog_btn_negative)
            btnNeg.visibility = View.VISIBLE
            btnNeg.text = "DELETE"
            btnNeg.setOnClickListener {
                dismissSafely(dialog)
                onDelete()
            }
        }

        val btnPos = view.findViewById<TextView>(R.id.vxx_dialog_btn_positive)
        btnPos.visibility = View.VISIBLE
        btnPos.text = "CLOSE"
        btnPos.setOnClickListener { dismissSafely(dialog) }

        showAndSize(dialog, context)
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
