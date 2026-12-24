package com.james.ytbrowser

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Holds the single GeckoRuntime for the app (GeckoView allows only one per process),
 * installs uBlock Origin and keeps it up to date, and installs the app's small helper extension.
 *
 * Created lazily from an Activity rather than Application.onCreate, because GeckoView's
 * content processes also run Application.onCreate and must not create a runtime.
 */
object Gecko {
    const val TAG = "YTBrowser"

    const val UBO_ID = "uBlock0@raymondhill.net"
    private const val UBO_BUNDLED_ASSET = "ublock.xpi"   // signed Firefox build, fallback for first run
    private const val UBO_RELEASES_API = "https://api.github.com/repos/gorhill/uBlock/releases/latest"

    // Our own extension: lets the app ask the page to go full screen (used on rotation)
    const val HELPER_ID = "helper@ytbrowser.james"
    private const val HELPER_URI = "resource://android/assets/helper/"
    const val HELPER_NATIVE_APP = "ytbrowser"

    private val main = Handler(Looper.getMainLooper())
    private var runtime: GeckoRuntime? = null

    /** Completes once uBlock Origin is installed (bundled or already present). */
    lateinit var ublockReady: GeckoResult<WebExtension>
        private set

    /** Completes once the helper extension is installed. */
    lateinit var helperReady: GeckoResult<WebExtension>
        private set

    /** Called with the uBO extension whenever it's installed or updated. Main thread. */
    private val ublockListeners = mutableListOf<(WebExtension) -> Unit>()
    @Volatile var ublock: WebExtension? = null
        private set

    fun onUblock(listener: (WebExtension) -> Unit) {
        ublockListeners += listener
        ublock?.let(listener)
    }

    fun runtime(context: Context): GeckoRuntime {
        runtime?.let { return it }
        val app = context.applicationContext

        val settings = GeckoRuntimeSettings.Builder()
            // Forwarding every web console message to logcat costs time on busy pages like YouTube
            .consoleOutput(false)
            .configFilePath(writeGeckoConfig(app))
            .build()
        val rt = GeckoRuntime.create(app, settings)
        runtime = rt

        // Auto-approve installs/updates of uBlock Origin only; refuse anything else.
        rt.webExtensionController.promptDelegate = object : WebExtensionController.PromptDelegate {
            override fun onInstallPromptRequest(
                extension: WebExtension,
                permissions: Array<String>,
                origins: Array<String>,
                dataCollectionPermissions: Array<String>
            ): GeckoResult<WebExtension.PermissionPromptResponse> {
                val ok = extension.id == UBO_ID
                return GeckoResult.fromValue(WebExtension.PermissionPromptResponse(ok, false, false))
            }

            override fun onUpdatePrompt(
                extension: WebExtension,
                newPermissions: Array<String>,
                newOrigins: Array<String>,
                newDataCollectionPermissions: Array<String>
            ): GeckoResult<AllowOrDeny> =
                if (extension.id == UBO_ID) GeckoResult.allow() else GeckoResult.deny()
        }

        helperReady = rt.webExtensionController.ensureBuiltIn(HELPER_URI, HELPER_ID)
        helperReady.accept(null) { err -> Log.e(TAG, "Helper extension failed to install", err) }

        ublockReady = setUpUblock(app, rt)
        ublockReady.accept(
            { ext ->
                if (ext == null) return@accept
                Log.i(TAG, "uBlock Origin ready: ${ext.metaData.version}")
                publishUblock(ext)
                checkForUblockUpdate(rt, ext)
            },
            { err -> Log.e(TAG, "uBlock Origin failed to install", err) }
        )
        return rt
    }

    /**
     * Gecko prefs the app needs. The rotate-to-fullscreen feature asks the page to go full screen
     * without a tap, which Gecko normally refuses; this pref allows it.
     */
    private fun writeGeckoConfig(context: Context): String {
        val file = File(context.filesDir, "geckoview-config.yaml")
        file.writeText(
            """
            prefs:
              full-screen-api.allow-trusted-requests-only: false
            """.trimIndent() + "\n"
        )
        return file.absolutePath
    }

    // ---- uBlock Origin install + updates ----

    private fun setUpUblock(context: Context, rt: GeckoRuntime): GeckoResult<WebExtension> {
        val controller = rt.webExtensionController
        return controller.list().then { list ->
            val existing = list?.firstOrNull { it.id == UBO_ID }
            when {
                // Already installed as an updatable extension - keep it (it may be newer than the bundled copy)
                existing != null && !existing.isBuiltIn -> GeckoResult.fromValue(existing)
                // Older app versions bundled uBO as a built-in, which can't be updated. Replace it.
                existing != null -> controller.uninstall(existing).then { installBundledUblock(context, rt) }
                else -> installBundledUblock(context, rt)
            }
        }
    }

    private fun installBundledUblock(context: Context, rt: GeckoRuntime): GeckoResult<WebExtension> {
        val file = File(context.cacheDir, UBO_BUNDLED_ASSET)
        context.assets.open(UBO_BUNDLED_ASSET).use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        Log.i(TAG, "Installing bundled uBlock Origin")
        return rt.webExtensionController.install(file.toURI().toString())
    }

    /** Checks uBO's GitHub releases and installs the latest Firefox build if it's newer. */
    private fun checkForUblockUpdate(rt: GeckoRuntime, current: WebExtension) {
        val installed = current.metaData.version
        thread(name = "ubo-update-check") {
            try {
                val conn = URL(UBO_RELEASES_API).openConnection() as HttpURLConnection
                conn.connectTimeout = 10_000
                conn.readTimeout = 10_000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                val release = conn.inputStream.bufferedReader().use { JSONObject(it.readText()) }
                conn.disconnect()

                val latest = release.getString("tag_name")
                if (!isNewer(latest, installed)) {
                    Log.i(TAG, "uBlock Origin is up to date ($installed)")
                    return@thread
                }
                val assets = release.getJSONArray("assets")
                val xpiUrl = (0 until assets.length())
                    .map { assets.getJSONObject(it) }
                    .firstOrNull { it.getString("name").endsWith(".firefox.signed.xpi") }
                    ?.getString("browser_download_url")
                if (xpiUrl == null) {
                    Log.w(TAG, "uBlock Origin $latest has no Firefox build to install")
                    return@thread
                }
                Log.i(TAG, "Updating uBlock Origin $installed -> $latest")
                main.post {
                    rt.webExtensionController.install(xpiUrl).accept(
                        { ext -> if (ext != null) { Log.i(TAG, "uBlock Origin updated to ${ext.metaData.version}"); publishUblock(ext) } },
                        { err ->
                            // uBO deliberately postpones updates while it's running so it doesn't
                            // reload mid-browsing; Gecko then applies the update on the next app start.
                            if (err is WebExtension.InstallException &&
                                err.code == WebExtension.InstallException.ErrorCodes.ERROR_POSTPONED
                            ) {
                                Log.i(TAG, "uBlock Origin $latest downloaded; it will be applied next time the app starts")
                            } else {
                                Log.e(TAG, "uBlock Origin update failed", err)
                            }
                        }
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't check for uBlock Origin updates: ${e.message}")
            }
        }
    }

    private fun publishUblock(ext: WebExtension) {
        main.post {
            ublock = ext
            ublockListeners.forEach { it(ext) }
        }
    }

    /** True if version a (e.g. "1.78.0") is higher than version b. */
    private fun isNewer(a: String, b: String): Boolean {
        val pa = a.trimStart('v').split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val pb = b.trimStart('v').split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
