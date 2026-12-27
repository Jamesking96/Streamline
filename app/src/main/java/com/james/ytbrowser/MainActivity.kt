package com.james.ytbrowser

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.util.Rational
import org.mozilla.geckoview.MediaSession
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Insets
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ImageView
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.window.OnBackInvokedDispatcher
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import org.json.JSONObject

class MainActivity : Activity() {

    companion object {
        private const val START_URL = "https://m.youtube.com/"
    }

    private val isTv by lazy { Tv.isTv(this) }
    private lateinit var container: FrameLayout
    private lateinit var geckoView: GeckoView
    private lateinit var session: GeckoSession
    private var canGoBack = false
    private var isFullscreen = false
    private var currentUrl: String? = null

    // Rotate-to-fullscreen state
    private var helperPort: WebExtension.Port? = null
    private var rotationFullscreenRequested = false
    private var fullscreenFromRotation = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // GeckoView doesn't support padding on itself (its drawing and touch coordinates get out of
        // step), so it sits inside a plain container and the container takes the system-bar padding.
        container = FrameLayout(this)
        geckoView = SwipeBackGeckoView(this).also { it.listener = swipeBackListener }
        container.addView(
            geckoView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        addSwipeBackIndicator()
        showLoadingScreen()
        setContentView(container)
        applySystemBarPadding()

        Gecko.onStatus(statusListener)
        val runtime = Gecko.runtime(this)
        session = GeckoSession(
            if (isTv) {
                // YouTube's TV interface: a TV user agent, laid out like a desktop page
                GeckoSessionSettings.Builder()
                    .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
                    .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_DESKTOP)
                    .userAgentOverride(Tv.userAgent(intent))
                    .build()
            } else {
                GeckoSessionSettings.Builder()
                    .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                    .build()
            }
        )
        session.navigationDelegate = navigationDelegate
        session.contentDelegate = contentDelegate
        session.permissionDelegate = permissionDelegate
        session.mediaSessionDelegate = mediaDelegate
        session.progressDelegate = progressDelegate
        session.open(runtime)
        registerPipControls()
        geckoView.setSession(session)

        // uBO updates its toolbar badge (blocked count) on almost every request. With no handler on
        // this session, every update is still sent to the app and logged as unhandled, which slows
        // things down. This empty delegate accepts and ignores them (re-attached after uBO updates).
        Gecko.onUblock { ext ->
            session.webExtensionController.setActionDelegate(ext, object : WebExtension.ActionDelegate {})
        }

        // Load YouTube once the helper is connected and uBO has had its chance to install, so the
        // first page is already ad-blocked and rotate-to-fullscreen works from the start.
        Gecko.helperReady.then(
            { helper ->
                if (helper != null) {
                    session.webExtensionController.setMessageDelegate(
                        helper, helperMessageDelegate, Gecko.HELPER_NATIVE_APP
                    )
                }
                loading?.setProgress(30)
                Gecko.ublockReady
            },
            { GeckoResult.fromValue<WebExtension>(null) }
        ).accept(
            { loadStartPage() },
            { loadStartPage() }
        )

        // Android 13+ back handling (needed because targetSdk 36 uses predictive back)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) {
                // On a TV, Back already went to YouTube's page as Escape (dispatchKeyEvent), and
                // YouTube asks before leaving; never close the app here as well.
                if (isTv) return@registerOnBackInvokedCallback
                if (!handleBack()) finish()
            }
        }
    }

    // ---- Loading screen ----
    //
    // Covers the page from launch until YouTube's first page has loaded. The bar moves through the
    // startup steps (browser engine 10%, helper 30%, ad blocker 45%) and then follows the page load.

    private var loading: LoadingScreen? = null
    private var startPageRequested = false
    private val loadTimers = android.os.Handler(android.os.Looper.getMainLooper())

    private val statusListener: (Gecko.Status, String) -> Unit = { kind, text ->
        val screen = loading
        when {
            screen != null && kind == Gecko.Status.STEP -> {
                screen.setStep(text)
                if (text.startsWith("Starting the browser")) screen.setProgress(10)
            }
            screen != null -> screen.addNotice(kind, text)
            // Notices that arrive once YouTube is already showing (e.g. an update downloaded later)
            kind != Gecko.Status.STEP -> android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private fun showLoadingScreen() {
        val screen = LoadingScreen(this, isTv) { retryStartPage() }
        container.addView(
            screen,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        screen.setProgress(5)
        screen.requestFocus()
        loading = screen
    }

    private fun loadStartPage() {
        if (startPageRequested) return
        startPageRequested = true
        loading?.apply { setProgress(45); setStep("Opening YouTube") }
        startLoadTimers()
        session.loadUri(startUrl(intent))
    }

    private fun retryStartPage() {
        loading?.apply { clearError(45); setStep("Opening YouTube") }
        startLoadTimers()
        session.loadUri(startUrl(intent))
    }

    /** A gentle note if it's slow, and an error with Retry if it never finishes. */
    private fun startLoadTimers() {
        loadTimers.removeCallbacksAndMessages(null)
        loadTimers.postDelayed({
            loading?.addNotice(Gecko.Status.WARNING, "This is taking longer than usual…")
        }, if (isTv) 45_000L else 25_000L)
        loadTimers.postDelayed({
            loading?.showError(
                "YouTube is taking too long to load",
                "The connection may be slow. Check the internet connection, then try again."
            )
        }, 120_000L)
    }

    private fun startPageLoaded() {
        val screen = loading ?: return
        if (screen.hasError) return
        loadTimers.removeCallbacksAndMessages(null)
        loading = null
        screen.setProgress(100)
        screen.setStep("Ready")
        // Leave update notices or warnings up for a moment so they can be read
        val hold = if (screen.noticeCount > 0) 3000L else 250L
        loadTimers.postDelayed({
            screen.dismiss()
            geckoView.requestFocus()
        }, hold)
    }

    private fun showLoadError(error: org.mozilla.geckoview.WebRequestError) {
        val screen = loading ?: return
        loadTimers.removeCallbacksAndMessages(null)
        val device = if (isTv) "TV" else "phone"
        val (title, detail) = when {
            error.code == org.mozilla.geckoview.WebRequestError.ERROR_UNKNOWN_HOST ||
                error.code == org.mozilla.geckoview.WebRequestError.ERROR_OFFLINE ||
                error.category == org.mozilla.geckoview.WebRequestError.ERROR_CATEGORY_NETWORK ->
                "Can't reach YouTube" to "Check that this $device is connected to the internet, then try again."
            error.category == org.mozilla.geckoview.WebRequestError.ERROR_CATEGORY_SECURITY ->
                "Couldn't connect to YouTube securely" to
                    "The $device's date and time may be wrong, or this network may be blocking YouTube."
            else -> "YouTube didn't load" to "Something went wrong (error ${error.code}). Try again in a moment."
        }
        Log.w(Gecko.TAG, "Start page failed: ${error.category}/${error.code}")
        screen.showError(title, detail)
    }

    private val progressDelegate = object : GeckoSession.ProgressDelegate {
        override fun onProgressChange(session: GeckoSession, progress: Int) {
            if (startPageRequested) loading?.setProgress(45 + progress * 50 / 100)
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            if (startPageRequested && success) startPageLoaded()
        }
    }

    /** A YouTube link passed in the launch intent (e.g. `adb shell am start ... -d <url>`), else the home page. */
    private fun startUrl(intent: Intent?): String =
        intent?.dataString?.takeIf { DomainPolicy.isAllowed(it) && it.startsWith("https://") }
            ?: if (isTv) Tv.START_URL else START_URL

    /**
     * TV remote: Back goes to the YouTube page as Escape, which is its "back" key, so it closes
     * menus and steps back inside YouTube's TV interface. YouTube asks before leaving and then
     * closes the window, which closes the app (onCloseRequest).
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Back while the loading screen is up leaves the app
        if (isTv && loading != null && event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) finish()
            return true
        }
        if (isTv && event.keyCode == KeyEvent.KEYCODE_BACK && !isInPictureInPictureMode) {
            geckoView.dispatchKeyEvent(
                KeyEvent(
                    event.downTime, event.eventTime, event.action, KeyEvent.KEYCODE_ESCAPE,
                    event.repeatCount, event.metaState
                )
            )
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Development: `adb shell am start -n com.james.ytbrowser/.MainActivity --ez probe true`
        // Development: try TV connections without a rebuild: --es navB64 <tv-nav/1 JSON, base64>
        intent.getStringExtra("navB64")?.let { b64 ->
            val json = String(android.util.Base64.decode(b64, android.util.Base64.DEFAULT))
            helperPort?.postMessage(JSONObject().put("action", "nav").put("data", JSONObject(json)))
            return
        }
        intent.getStringExtra("helper")?.let { action ->
            helperPort?.postMessage(JSONObject().put("action", action))
            return
        }
        if (intent.getBooleanExtra("probe", false)) {
            helperPort?.postMessage(JSONObject().put("action", "probe"))
            return
        }
        val url = intent.dataString
        if (url != null && DomainPolicy.isAllowed(url) && url.startsWith("https://")) session.loadUri(url)
    }

    @Deprecated("Used only below Android 13")
    override fun onBackPressed() {
        if (!handleBack()) super.onBackPressed()
    }

    private fun handleBack(): Boolean = when {
        isFullscreen -> { session.exitFullScreen(); true }
        canGoBack -> { session.goBack(); true }
        else -> false
    }

    // ---- Navigation: keep the app on YouTube ----

    private val navigationDelegate = object : GeckoSession.NavigationDelegate {
        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            this@MainActivity.canGoBack = canGoBack
        }

        override fun onLocationChange(
            session: GeckoSession,
            url: String?,
            perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
            hasUserGesture: Boolean
        ) {
            currentUrl = url
        }

        override fun onLoadRequest(
            session: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest
        ): GeckoResult<AllowOrDeny> {
            if (DomainPolicy.isAllowed(request.uri)) return GeckoResult.allow()
            Log.i(Gecko.TAG, "Blocked navigation to ${request.uri}")
            openExternally(request.uri)
            return GeckoResult.deny()
        }

        // The first page failed: show why on the loading screen, with Retry
        override fun onLoadError(
            session: GeckoSession,
            uri: String?,
            error: org.mozilla.geckoview.WebRequestError
        ): GeckoResult<String>? {
            if (loading != null) showLoadError(error)
            return null
        }

        // Links that try to open a new window/tab: load them here if allowed, else hand off
        override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
            if (DomainPolicy.isAllowed(uri)) session.loadUri(uri) else openExternally(uri)
            return null
        }
    }

    private fun openExternally(url: String) {
        val uri = Uri.parse(url)
        if (uri.scheme != "http" && uri.scheme != "https") return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (e: ActivityNotFoundException) {
            Log.w(Gecko.TAG, "No app to open $url")
        }
    }

    // ---- Site permissions: allow what video playback needs, refuse the rest ----

    private val permissionDelegate = object : GeckoSession.PermissionDelegate {
        override fun onContentPermissionRequest(
            session: GeckoSession,
            perm: GeckoSession.PermissionDelegate.ContentPermission
        ): GeckoResult<Int> {
            val allow = when (perm.permission) {
                GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE,
                GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE,
                GeckoSession.PermissionDelegate.PERMISSION_PERSISTENT_STORAGE,
                GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS -> true
                else -> false
            }
            Log.i(Gecko.TAG, "Permission ${perm.permission} for ${perm.uri}: ${if (allow) "allow" else "deny"}")
            return GeckoResult.fromValue(
                if (allow) GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                else GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY
            )
        }
    }

    // ---- Fullscreen video ----

    private val contentDelegate = object : GeckoSession.ContentDelegate {
        override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
            setFullscreen(fullScreen)
        }

        // The page asked to close its window (YouTube's TV "Exit" button): close the app
        override fun onCloseRequest(session: GeckoSession) {
            finish()
        }

        override fun onCrash(session: GeckoSession) {
            Log.e(Gecko.TAG, "Content process crashed; reloading")
            session.close()
            recreate()
        }
    }

    // ---- Pop-out player (Android picture-in-picture) ----
    //
    // When a video is playing and you press Home, the app shrinks into Android's floating video
    // window. Android draws the window and its close / expand buttons and lets you drag and pinch
    // to resize it; the app supplies the aspect ratio and the play-pause / skip buttons.

    private var mediaSession: MediaSession? = null
    private var isPlaying = false
    private var videoPosition = -1.0
    private var videoAspect = Rational(16, 9)
    private var pipJustClosed = false            // left PiP without coming back to the full app

    private val mediaDelegate = object : MediaSession.Delegate {
        override fun onActivated(session: GeckoSession, mediaSession: MediaSession) {
            this@MainActivity.mediaSession = mediaSession
        }

        override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) {
            this@MainActivity.mediaSession = null
            setPlaying(false)
        }

        override fun onPlay(session: GeckoSession, mediaSession: MediaSession) = setPlaying(true)
        override fun onPause(session: GeckoSession, mediaSession: MediaSession) = setPlaying(false)
        override fun onStop(session: GeckoSession, mediaSession: MediaSession) = setPlaying(false)

        override fun onPositionState(
            session: GeckoSession, mediaSession: MediaSession, state: MediaSession.PositionState
        ) {
            videoPosition = state.position
        }

        override fun onFullscreen(
            session: GeckoSession, mediaSession: MediaSession, enabled: Boolean,
            meta: MediaSession.ElementMetadata?
        ) {
            // Use the real video shape for the pop-out window (Android allows 1:2.39 to 2.39:1)
            if (meta != null && meta.width > 0 && meta.height > 0) {
                val ratio = meta.width.toDouble() / meta.height
                if (ratio in 0.42..2.39) {
                    videoAspect = Rational(meta.width.toInt(), meta.height.toInt())
                    updatePipParams()
                }
            }
        }
    }

    private fun setPlaying(playing: Boolean) {
        if (isPlaying != playing) Log.i(Gecko.TAG, "Playback ${if (playing) "started" else "stopped"} on $currentUrl")
        // Something started playing while the app is off the screen (e.g. YouTube autoplaying the
        // next video): stop it straight away
        if (playing && offScreen && !isInPictureInPictureMode) {
            Log.i(Gecko.TAG, "Playback started while off the screen: pausing")
            mediaSession?.pause()
        }
        isPlaying = playing
        // Keep the screen on (and the TV's screensaver off) while a video plays
        if (playing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updatePipParams()
    }

    private fun isVideoPage() = isWatchPage() || isShortsPage()

    private fun pipParams(): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(videoAspect)
            .setActions(pipActions())
        if (Build.VERSION.SDK_INT >= 31) {
            // Android 12+: go to the pop-out automatically (and smoothly) when Home is pressed mid-video
            builder.setAutoEnterEnabled(isPlaying && isVideoPage() && !isTv)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    private fun updatePipParams() {
        if (isFinishing || isDestroyed) return
        try {
            setPictureInPictureParams(pipParams())
        } catch (e: IllegalStateException) {
            Log.w(Gecko.TAG, "Couldn't update pop-out settings: ${e.message}")
        }
    }

    /** Ask the page to show only the video (or go back to normal). */
    private fun sendPipLayout(on: Boolean) {
        helperPort?.postMessage(JSONObject().put("action", if (on) "pipEnter" else "pipExit"))
    }

    /** Home pressed. Switch the page to video-only *before* the pop-out opens, then open it on Android 8-11. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        Log.i(Gecko.TAG, "Leaving app: playing=$isPlaying videoPage=${isVideoPage()} media=${mediaSession != null} helper=${helperPort != null}")
        if (isTv || !isPlaying || !isVideoPage()) return
        sendPipLayout(true)
        if (Build.VERSION.SDK_INT < 31) {   // Android 12+ opens it automatically (auto-enter)
            try {
                enterPictureInPictureMode(pipParams())
            } catch (e: IllegalStateException) {
                Log.w(Gecko.TAG, "Couldn't open pop-out: ${e.message}")
            }
        }
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        if (inPip) {
            pipJustClosed = false
            swipeIndicator.alpha = 0f
            sendPipLayout(true)
        } else {
            // Either expanded back to the full app (onResume follows) or closed with X (onStop follows)
            pipJustClosed = true
            sendPipLayout(false)
        }
    }

    override fun onResume() {
        super.onResume()
        pipJustClosed = false
        // Back in the full app (also covers the case where the pop-out never opened)
        if (!isInPictureInPictureMode) sendPipLayout(false)
    }

    private var offScreen = false   // stopped and not in the pop-out: nothing should play

    override fun onStart() {
        super.onStart()
        if (offScreen) {
            offScreen = false
            session.setActive(true)
        }
    }

    override fun onStop() {
        super.onStop()
        // The app is off the screen: closed, Home pressed on a TV, another app opened, the pop-out
        // closed with its X, or the screen turned off. Don't keep playing unseen, and put the page
        // to sleep so YouTube stops working in the background. (Going into the pop-out window
        // doesn't stop the app, so the video carries on there.)
        pipJustClosed = false
        if (!isInPictureInPictureMode && !isChangingConfigurations) {
            offScreen = true
            pausePlayback()
            session.setActive(false)
        }
    }

    private fun pausePlayback() {
        if (isPlaying) Log.i(Gecko.TAG, "App left the screen: pausing")
        mediaSession?.pause()
    }

    // Play / pause / skip buttons inside the pop-out window

    private val pipControlAction by lazy { "$packageName.PIP_CONTROL" }

    private val pipControlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val media = mediaSession ?: return
            when (intent.getStringExtra("control")) {
                "play" -> media.play()
                "pause" -> media.pause()
                "rewind" -> seekBy(media, -10.0)
                "forward" -> seekBy(media, 10.0)
            }
        }
    }

    private fun seekBy(media: MediaSession, seconds: Double) {
        if (videoPosition >= 0) media.seekTo((videoPosition + seconds).coerceAtLeast(0.0), false)
        else if (seconds > 0) media.seekForward() else media.seekBackward()
    }

    private fun registerPipControls() {
        val filter = IntentFilter(pipControlAction)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(pipControlReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(pipControlReceiver, filter)
        }
    }

    private fun pipAction(control: String, icon: Int, label: Int, requestCode: Int): RemoteAction {
        val intent = Intent(pipControlAction).setPackage(packageName).putExtra("control", control)
        val pending = PendingIntent.getBroadcast(
            this, requestCode, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val title = getString(label)
        return RemoteAction(Icon.createWithResource(this, icon), title, title, pending)
    }

    private fun pipActions(): List<RemoteAction> = listOf(
        pipAction("rewind", R.drawable.ic_pip_rewind, R.string.pip_rewind, 1),
        if (isPlaying) pipAction("pause", R.drawable.ic_pip_pause, R.string.pip_pause, 2)
        else pipAction("play", R.drawable.ic_pip_play, R.string.pip_play, 3),
        pipAction("forward", R.drawable.ic_pip_forward, R.string.pip_forward, 4),
    )

    override fun onDestroy() {
        try { unregisterReceiver(pipControlReceiver) } catch (_: IllegalArgumentException) {}
        Gecko.removeStatusListener(statusListener)
        loadTimers.removeCallbacksAndMessages(null)
        // The app is closing (Back out of it, YouTube's Exit, or closed from the recent apps):
        // shut the page down so nothing keeps playing in the background.
        if (!isChangingConfigurations) {
            mediaSession?.pause()
            session.close()
        }
        super.onDestroy()
    }

    // ---- Pull down at the top of a page to go back ----

    private lateinit var swipeIndicator: ImageView
    private var swipeIndicatorSize = 0
    private var swipeArmed = false   // pulled far enough; used to vibrate once on crossing

    private fun addSwipeBackIndicator() {
        val density = resources.displayMetrics.density
        swipeIndicatorSize = (44 * density).toInt()
        swipeIndicator = ImageView(this).apply {
            setImageResource(R.drawable.swipe_back_indicator)
            alpha = 0f
            translationY = -swipeIndicatorSize.toFloat()
            elevation = 6 * density
            contentDescription = getString(R.string.swipe_back)
        }
        container.addView(
            swipeIndicator,
            FrameLayout.LayoutParams(swipeIndicatorSize, swipeIndicatorSize, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        )
    }

    private fun isShortsPage(): Boolean =
        currentUrl?.let { Uri.parse(it).path }?.startsWith("/shorts") == true

    private val swipeBackListener = object : SwipeBackGeckoView.Listener {
        // Not on Shorts (swiping down there goes to the previous Short), not in full screen video,
        // and only when there's a page to go back to.
        override fun swipeBackAllowed() = !isTv && canGoBack && !isFullscreen && !isShortsPage()

        override fun onSwipeBackProgress(progress: Float) {
            val p = progress.coerceAtMost(1f)
            val travel = swipeIndicatorSize + 32 * resources.displayMetrics.density
            swipeIndicator.translationY = -swipeIndicatorSize + p * travel
            swipeIndicator.alpha = p
            val armed = progress >= 1f
            swipeIndicator.scaleX = if (armed) 1.15f else 1f
            swipeIndicator.scaleY = swipeIndicator.scaleX
            if (armed && !swipeArmed) {
                swipeIndicator.performHapticFeedback(
                    if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
                    else HapticFeedbackConstants.VIRTUAL_KEY
                )
            }
            swipeArmed = armed
        }

        override fun onSwipeBack() {
            swipeArmed = false
            if (canGoBack) session.goBack()
        }
    }

    // ---- Rotate to full screen ----

    /** Channel to the helper extension's content script on the YouTube page. */
    private val helperMessageDelegate = object : WebExtension.MessageDelegate {
        override fun onConnect(port: WebExtension.Port) {
            helperPort = port
            // On a TV, hand the page the connections made in the TV Navigation Designer
            if (isTv) TvNavigation.load(this@MainActivity)?.let {
                port.postMessage(JSONObject().put("action", "nav").put("data", it))
            }
            port.setDelegate(object : WebExtension.PortDelegate {
                override fun onPortMessage(message: Any, port: WebExtension.Port) {
                    // The page reports the video's size so the pop-out window matches its shape
                    val msg = message as? JSONObject ?: return
                    if (msg.optString("type") == "log") {
                        Log.i(Gecko.TAG, "page: ${msg.optString("text")}")
                        return
                    }
                    if (msg.optString("type") == "probe") {
                        msg.optString("text").lines().forEach { Log.i(Gecko.TAG, "probe: $it") }
                        return
                    }
                    if (msg.optString("type") == "press") {   // following a TV connection
                        TvNavigation.press(geckoView, msg.optString("key"))
                        return
                    }
                    if (msg.optString("type") == "export") {   // a page for the TV Navigation Designer
                        TvNavigation.saveExport(this@MainActivity, msg.optJSONObject("data"))
                        return
                    }
                    if (msg.optString("type") != "videoSize") return
                    val w = msg.optInt("width")
                    val h = msg.optInt("height")
                    if (w <= 0 || h <= 0) return
                    // Android only allows shapes between 1:2.39 (tall) and 2.39:1 (wide)
                    val ratio = (w.toDouble() / h).coerceIn(1 / 2.39 + 0.01, 2.39 - 0.01)
                    val newAspect = Rational((ratio * 1000).toInt(), 1000)
                    if (newAspect != videoAspect) {
                        videoAspect = newAspect
                        updatePipParams()
                    }
                }

                override fun onDisconnect(port: WebExtension.Port) {
                    if (helperPort == port) helperPort = null
                }
            })
        }
    }

    private fun isWatchPage(): Boolean {
        val path = currentUrl?.let { Uri.parse(it).path } ?: return false
        return path.startsWith("/watch") || path.startsWith("/live/")
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (isInPictureInPictureMode || isTv) return   // the pop-out's shape, or a TV, isn't a phone rotation
        val landscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        when {
            // Turned sideways on a video: go full screen
            landscape && !isFullscreen && isWatchPage() -> {
                val port = helperPort ?: return
                rotationFullscreenRequested = true
                port.postMessage(JSONObject().put("action", "enterFullscreen"))
            }
            // Turned back upright after rotating into full screen: leave it
            !landscape && isFullscreen && fullscreenFromRotation -> session.exitFullScreen()
        }
    }

    private fun setFullscreen(on: Boolean) {
        isFullscreen = on
        if (on) {
            fullscreenFromRotation = rotationFullscreenRequested
            rotationFullscreenRequested = false
        } else {
            fullscreenFromRotation = false
        }
        if (isInPictureInPictureMode) {
            // Inside the pop-out: leave orientation and system bars alone
            container.requestApplyInsets()
            return
        }
        // Full screen from the player's button: lock to landscape (the usual YouTube behaviour).
        // Full screen from rotating: leave rotation free so turning the phone upright exits again.
        requestedOrientation =
            if (on && !fullscreenFromRotation) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        if (Build.VERSION.SDK_INT >= 30) {
            val controller = window.insetsController ?: return
            if (on) {
                controller.hide(WindowInsets.Type.systemBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                controller.show(WindowInsets.Type.systemBars())
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (on) {
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            } else 0
        }
        container.requestApplyInsets()
    }

    /** Android 15+ draws apps edge-to-edge, so keep the page clear of the status and nav bars. */
    private fun applySystemBarPadding() {
        container.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = if (isFullscreen) Insets.NONE else insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            }
            insets
        }
    }
}
