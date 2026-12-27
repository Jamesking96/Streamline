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

    // ---- Startup status, shown on the loading screen ----

    enum class Status { STEP, UPDATE, WARNING }

    private val statusListeners = mutableListOf<(Status, String) -> Unit>()
    private val notices = mutableListOf<Pair<Status, String>>()   // updates and warnings so far

    /** Listen for startup steps, update notices and problems. Past notices are replayed. Main thread. */
    fun onStatus(listener: (Status, String) -> Unit) {
        statusListeners += listener
        notices.forEach { listener(it.first, it.second) }
    }

    fun removeStatusListener(listener: (Status, String) -> Unit) {
        statusListeners -= listener
    }

    private fun status(kind: Status, text: String) {
        main.post {
            if (kind != Status.STEP) notices += kind to text
            statusListeners.toList().forEach { it(kind, text) }
        }
    }

    fun runtime(context: Context): GeckoRuntime {
        runtime?.let { return it }
        val app = context.applicationContext
        status(Status.STEP, "Starting the browser engine")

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
        helperReady.accept(null) { err ->
            Log.e(TAG, "Helper extension failed to install", err)
            status(Status.WARNING, "Some extras (TV remote shortcuts, pop-out sizing) couldn't start")
        }

        ublockReady = setUpUblock(app, rt)
        ublockReady.accept(
            { ext ->
                if (ext == null) return@accept
                Log.i(TAG, "uBlock Origin ready: ${ext.metaData.version}")
                status(Status.STEP, "Ad blocker ready")
                publishUblock(ext)
                checkForUblockUpdate(rt, ext)
            },
            { err ->
                Log.e(TAG, "uBlock Origin failed to install", err)
                status(Status.WARNING, "The ad blocker couldn't start, so ads may show. Restart Streamline to try again.")
            }
        )
        checkForAppUpdate(app)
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
              # Memory (TVs have little): the app only ever shows one page, so don't keep a spare
              # page process ready for new tabs, or old pages in memory for the back button.
              dom.ipc.processPrelaunch.enabled: false
              browser.sessionhistory.max_total_viewers: 0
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
                existing != null && !existing.isBuiltIn -> {
                    status(Status.STEP, "Starting the ad blocker")
                    GeckoResult.fromValue(existing)
                }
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
        status(Status.STEP, "Setting up the ad blocker (first start, this takes a little longer)")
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
                status(Status.UPDATE, "Ad blocker update found ($installed → ${latest.trimStart('v')}), downloading")
                main.post {
                    rt.webExtensionController.install(xpiUrl).accept(
                        { ext ->
                            if (ext != null) {
                                Log.i(TAG, "uBlock Origin updated to ${ext.metaData.version}")
                                status(Status.UPDATE, "Ad blocker updated to ${ext.metaData.version}")
                                publishUblock(ext)
                            }
                        },
                        { err ->
                            // uBO deliberately postpones updates while it's running so it doesn't
                            // reload mid-browsing; Gecko then applies the update on the next app start.
                            if (err is WebExtension.InstallException &&
                                err.code == WebExtension.InstallException.ErrorCodes.ERROR_POSTPONED
                            ) {
                                Log.i(TAG, "uBlock Origin $latest downloaded; it will be applied next time the app starts")
                                status(Status.UPDATE, "Ad blocker ${latest.trimStart('v')} is downloaded and will be used next time you open Streamline")
                            } else {
                                Log.e(TAG, "uBlock Origin update failed", err)
                                status(Status.WARNING, "The ad blocker update couldn't be installed; the current version is still working")
                            }
                        }
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't check for uBlock Origin updates: ${e.message}")
                status(Status.WARNING, "Couldn't check for ad blocker updates (is the internet connected?)")
            }
        }
    }

    // ---- Streamline's own updates ----

    private const val APP_RELEASES_API = "https://api.github.com/repos/Jamesking96/Streamline/releases/latest"

    /**
     * Says so on the loading screen if a newer Streamline has been published as a GitHub release.
     * Quiet if there are no releases, the repository isn't public, or there's no internet.
     */
    private fun checkForAppUpdate(context: Context) {
        val installed = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: return
        } catch (e: Exception) { return }
        thread(name = "app-update-check") {
            try {
                val conn = URL(APP_RELEASES_API).openConnection() as HttpURLConnection
                conn.connectTimeout = 10_000
                conn.readTimeout = 10_000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                if (conn.responseCode != 200) { conn.disconnect(); return@thread }
                val latest = conn.inputStream.bufferedReader().use { JSONObject(it.readText()) }.getString("tag_name")
                conn.disconnect()
                if (isNewer(latest, installed)) {
                    Log.i(TAG, "Streamline $latest is available (installed $installed)")
                    status(Status.UPDATE, "Streamline ${latest.trimStart('v')} is available on GitHub (you have $installed)")
                }
            } catch (e: Exception) {
                Log.i(TAG, "Couldn't check for Streamline updates: ${e.message}")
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
