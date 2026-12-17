package org.tuxjs

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import org.tuxjs.data.ScriptRecord
import org.tuxjs.data.ScriptStore

object Shortcuts {
    const val ACTION = "org.tuxjs.RUN"
    const val EXTRA_SCRIPT = "org.tuxjs.SCRIPT_ID"

    fun isSupported(ctx: Context): Boolean = try {
        ShortcutManagerCompat.isRequestPinShortcutSupported(ctx)
    } catch (_: Exception) {
        false
    }

    fun idOf(id: String) = "script-$id"

    private fun buildIcon(ctx: Context, store: ScriptStore, s: ScriptRecord): IconCompat {
        val size = 192
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bg = if (s.iconColor == -1) Color.parseColor("#E8EDF3") else s.iconColor
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bg; style = Paint.Style.FILL }
        canvas.drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), 42f, 42f, paint)

        val iconName = s.icon.trim()
        if (iconName.startsWith("emoji:")) {
            val emoji = iconName.removePrefix("emoji:").ifBlank { "📜" }
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#334155")
                textSize = 92f
                textAlign = Paint.Align.CENTER
            }
            val y = size / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(emoji, size / 2f, y, textPaint)
            return IconCompat.createWithBitmap(bmp)
        }

        val iconFile = store.iconFile(iconName)
        val src = iconFile?.takeIf { it.isFile }?.let { android.graphics.BitmapFactory.decodeFile(it.absolutePath) }
        if (src != null) {
            val pad = 28f
            val dst = RectF(pad, pad, size - pad, size - pad)
            val srcRatio = src.width.toFloat() / src.height.toFloat().coerceAtLeast(1f)
            val dstRatio = dst.width() / dst.height().coerceAtLeast(1f)
            val draw = if (srcRatio > dstRatio) {
                val h = dst.width() / srcRatio
                RectF(dst.left, dst.centerY() - h / 2f, dst.right, dst.centerY() + h / 2f)
            } else {
                val w = dst.height() * srcRatio
                RectF(dst.centerX() - w / 2f, dst.top, dst.centerX() + w / 2f, dst.bottom)
            }
            canvas.drawBitmap(src, null, draw, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            src.recycle()
        } else {
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#334155")
                textSize = 72f
                textAlign = Paint.Align.CENTER
            }
            val label = s.displayName().trim().take(1).ifBlank { "T" }.uppercase()
            val y = size / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(label, size / 2f, y, textPaint)
        }
        return IconCompat.createWithBitmap(bmp)
    }

    private fun info(ctx: Context, store: ScriptStore, s: ScriptRecord): ShortcutInfoCompat {
        val label = s.displayName().ifBlank { "TuxedoJS" }
        val intent = Intent(ctx, MainActivity::class.java).apply {
            action = ACTION
            data = Uri.parse("tuxjs://script/${s.id}")
            putExtra(EXTRA_SCRIPT, s.id)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return ShortcutInfoCompat.Builder(ctx, idOf(s.id))
            .setShortLabel(label)
            .setLongLabel(label)
            .setIcon(buildIcon(ctx, store, s))
            .setIntent(intent)
            .build()
    }

    fun pin(ctx: Context, store: ScriptStore, s: ScriptRecord): Boolean {
        if (!isSupported(ctx)) return false
        return try {
            ShortcutManagerCompat.requestPinShortcut(ctx, info(ctx, store, s), null)
        } catch (_: Exception) {
            false
        }
    }
}
