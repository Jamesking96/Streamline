package com.james.ytbrowser

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import org.json.JSONObject
import java.io.File

/**
 * The app's side of the TV Navigation Designer support. The rules themselves run in the helper
 * extension (assets/helper/tvnav.js), next to YouTube's TV page.
 *
 * - load(): the connections, from assets/tv_navigation.json (written there by the designer's Send).
 * - press(): YouTube's TV pages only follow real key presses, so the helper asks the app to press
 *   remote keys for it while it follows a connection.
 * - saveExport(): a page described for the designer, saved where tools/tv_nav_export.ps1 picks it up.
 */
object TvNavigation {
    private const val ASSET = "tv_navigation.json"

    fun load(context: Context): JSONObject? = try {
        context.assets.open(ASSET).bufferedReader().use { JSONObject(it.readText()) }
            .takeIf { it.optString("format") == "tv-nav/1" }
    } catch (e: Exception) {
        Log.w(Gecko.TAG, "No TV navigation connections: ${e.message}")
        null
    }

    private val KEYS = mapOf(
        "up" to KeyEvent.KEYCODE_DPAD_UP,
        "down" to KeyEvent.KEYCODE_DPAD_DOWN,
        "left" to KeyEvent.KEYCODE_DPAD_LEFT,
        "right" to KeyEvent.KEYCODE_DPAD_RIGHT,
        "back" to KeyEvent.KEYCODE_ESCAPE,   // YouTube's TV pages use Escape as Back
    )

    fun press(view: View, key: String) {
        val code = KEYS[key] ?: return
        val now = SystemClock.uptimeMillis()
        view.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        view.dispatchKeyEvent(KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0))
    }

    /** Saves to <app files>/tv_export/<page id>.json; `adb pull` it from there. */
    fun saveExport(context: Context, page: JSONObject?) {
        if (page == null) {
            Log.w(Gecko.TAG, "Export: this page isn't one the designer knows")
            return
        }
        val dir = File(context.getExternalFilesDir(null), "tv_export").apply { mkdirs() }
        val file = File(dir, page.optString("id", "page") + ".json")
        file.writeText(page.toString(1))
        Log.i(Gecko.TAG, "Export: wrote ${file.absolutePath}")
    }
}
