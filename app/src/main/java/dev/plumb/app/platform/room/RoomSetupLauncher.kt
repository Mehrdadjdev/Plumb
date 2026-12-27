package dev.plumb.app.platform.room

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Opens the headset's own room setup (system room capture), where the user scans walls and
 * furniture. Spatial SDK 6.3.4 has no API for this; the action and package below are the ones a
 * real-device PICO Spatial app uses, so they are not guaranteed on every OS build. Returns false
 * when nothing can handle it (the PICO emulator has no room capture app), so the caller can offer
 * drawing the walls by hand instead.
 */
object RoomSetupLauncher {
    private const val ACTION = "pui.action.roomcapture"
    private const val PACKAGE = "com.pvr.roomcapture"

    fun open(context: Context): Boolean {
        val intent = Intent(ACTION).setPackage(PACKAGE).addCategory(Intent.CATEGORY_DEFAULT)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(context.packageManager) == null) {
            Log.i(TAG, "room setup: no handler for $ACTION in $PACKAGE")
            return false
        }
        return try {
            context.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "room setup: not found", e); false
        } catch (e: SecurityException) {
            Log.w(TAG, "room setup: not allowed", e); false
        }
    }

    private const val TAG = "Plumb"
}
