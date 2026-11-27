package com.kumo.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.AppCompatImageView
import com.google.android.material.bottomsheet.BottomSheetDialog

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

fun Context.copyText(text: String) {
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("url", text))
    if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
}

/** A simple action list in a bottom sheet. */
class ActionSheet(private val context: Context, title: String?) {
    private val dialog = BottomSheetDialog(context)
    private val root = LayoutInflater.from(context).inflate(R.layout.sheet_list, null)
    private val items = root.findViewById<LinearLayout>(R.id.sheet_items)

    init {
        val t = root.findViewById<TextView>(R.id.sheet_title)
        if (title.isNullOrBlank()) t.visibility = android.view.View.GONE else t.text = title
        dialog.setContentView(root)
    }

    fun add(icon: Int, label: Int, action: () -> Unit): ActionSheet = add(icon, context.getString(label), action)

    fun add(icon: Int, label: String, action: () -> Unit): ActionSheet {
        val v = LayoutInflater.from(context).inflate(R.layout.item_sheet_action, items, false)
        v.findViewById<ImageView>(R.id.action_icon).setImageResource(icon)
        v.findViewById<TextView>(R.id.action_label).text = label
        v.setOnClickListener { dialog.dismiss(); action() }
        items.addView(v)
        return this
    }

    fun show() = dialog.show()
}

/** ImageView that scales the image to its width and aligns it to the top (for tab thumbnails). */
class TopCropImageView @JvmOverloads constructor(c: Context, a: AttributeSet? = null) : AppCompatImageView(c, a) {
    init { scaleType = ScaleType.MATRIX }

    override fun setFrame(l: Int, t: Int, r: Int, b: Int): Boolean {
        val changed = super.setFrame(l, t, r, b)
        updateMatrix()
        return changed
    }

    override fun setImageBitmap(bm: Bitmap?) {
        super.setImageBitmap(bm)
        updateMatrix()
    }

    private fun updateMatrix() {
        val d = drawable ?: return
        val w = width - paddingLeft - paddingRight
        if (w <= 0 || d.intrinsicWidth <= 0) return
        val s = w.toFloat() / d.intrinsicWidth
        imageMatrix = Matrix().apply { setScale(s, s) }
    }
}
