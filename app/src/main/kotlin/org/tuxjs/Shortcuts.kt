package org.tuxjs

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import org.tuxjs.data.ScriptRecord

object Shortcuts {
    const val ACTION = "org.tuxjs.RUN"
    const val EXTRA_SCRIPT = "org.tuxjs.SCRIPT_ID"

    fun isSupported(ctx: Context): Boolean = try {
        ShortcutManagerCompat.isRequestPinShortcutSupported(ctx)
    } catch (_: Exception) {
        false
    }

    fun idOf(id: String) = "script-$id"

    private fun info(ctx: Context, s: ScriptRecord): ShortcutInfoCompat {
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
            .setIcon(IconCompat.createWithResource(ctx, android.R.drawable.sym_def_app_icon))
            .setIntent(intent)
            .build()
    }

    fun pin(ctx: Context, s: ScriptRecord): Boolean {
        if (!isSupported(ctx)) return false
        return try {
            ShortcutManagerCompat.requestPinShortcut(ctx, info(ctx, s), null)
        } catch (_: Exception) {
            false
        }
    }
}
