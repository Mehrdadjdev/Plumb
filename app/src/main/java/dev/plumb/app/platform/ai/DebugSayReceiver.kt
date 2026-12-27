package dev.plumb.app.platform.ai

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import dev.plumb.app.BuildConfig

/**
 * Debug builds only: lets a developer "say" a sentence from the computer, as if spoken, without a
 * microphone or a speech service (the emulator has neither):
 *
 *   adb shell am broadcast -a dev.plumb.app.debug.SAY --es text "put two wall cabinets here"
 *
 * Release builds never register it, so other apps can't drive Plumb.
 */
object DebugSayReceiver {
    const val ACTION = "dev.plumb.app.debug.SAY"

    /** Registers the receiver in debug builds; returns an unregister function (no-op in release). */
    fun register(context: Context, onSay: (String) -> Unit): () -> Unit {
        if (!BuildConfig.DEBUG) return {}
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val text = intent.getStringExtra("text")?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    Log.i("Plumb", "debug say: $text")
                    onSay(text)
                }
            }
        }
        context.registerReceiver(receiver, IntentFilter(ACTION), Context.RECEIVER_EXPORTED)
        return { runCatching { context.unregisterReceiver(receiver) } }
    }
}
