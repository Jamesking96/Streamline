package com.james.ytbrowser

import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration

/**
 * Android TV support. On a TV the app opens YouTube's own TV interface (youtube.com/tv), which is
 * built for a remote: big cards, a side menu, and arrow-key focus handled by the page itself.
 */
object Tv {
    const val START_URL = "https://www.youtube.com/tv"

    /**
     * YouTube only serves its TV interface to browsers that say they're a TV, and sends everything
     * else to the normal site. This is the user agent of a Cobalt-based TV YouTube app, which is what
     * YouTube expects on a TV.
     */
    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 12) Cobalt/25.lts.30.1034943-gold (unlike Gecko) " +
            "v8/8.8.278.17-jit gles Starboard/15, Streamline_ATV/1.0 (Sony, BRAVIA, Wireless)"

    /** The TV user agent, or one passed in for testing: `adb shell am start ... --es userAgent "<ua>"`. */
    fun userAgent(intent: Intent?): String =
        intent?.getStringExtra("userAgent")?.takeIf { it.isNotBlank() } ?: USER_AGENT

    fun isTv(context: Context): Boolean {
        val uiMode = context.getSystemService(UiModeManager::class.java)?.currentModeType
        return uiMode == Configuration.UI_MODE_TYPE_TELEVISION ||
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }
}
