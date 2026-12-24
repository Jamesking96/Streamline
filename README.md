# Streamline

An Android app for watching YouTube without ads. It's a small browser that only opens YouTube,
built on Mozilla's GeckoView engine with [uBlock Origin](https://github.com/gorhill/uBlock) built in.
Phone first; Android TV support is planned.

## Features
- **YouTube only:** links to other sites open in your normal browser instead.
- **uBlock Origin built in:** installed on first launch. On every start the app checks uBO's
  GitHub releases and installs a newer version if there is one (uBO applies it on the next start).
- **Pop-out player:** press Home while a video plays and it shrinks into a floating window showing
  just the video. Drag it, pinch to resize, and tap for play/pause, skip 10s, close and expand.
  Closing it pauses the video.
- **Rotate to full screen:** turn the phone sideways on a video to go full screen; upright to leave.
- **Pull down to go back:** at the top of a page, pull down and release (off on Shorts and in full screen).
- **uBlock Origin settings:** long-press the app icon and choose "uBlock settings".

## How it works
- `Gecko.kt` - the single GeckoView runtime, uBlock Origin install and update check, helper install.
- `MainActivity.kt` - the browser window, YouTube-only rule, full screen, pop-out player, gestures.
- `SwipeBackGeckoView.kt` - the pull-down-to-go-back gesture.
- `DomainPolicy.kt` - which sites may load.
- `assets/helper/` - the app's own small extension, running on YouTube pages. It:
  - keeps YouTube from pausing in the pop-out window (YouTube pauses non-Premium playback when it
    detects picture-in-picture or a hidden page),
  - shows only the video in the pop-out window and reports the video's size,
  - asks the page to go full screen when the phone is rotated.
  Bump its `version` in `manifest.json` after any change, or phones keep the old copy.
- `assets/ublock.xpi` - signed Firefox build of uBlock Origin 1.77.4, used only on first install.

## Versions
- GeckoView 162, AGP 9.5.3, Gradle 9.6.0, Kotlin 2.4.21 (AGP built-in Kotlin)
- compileSdk 37.2 (needed by GeckoView 162), targetSdk 36, minSdk 26

## Build and install
```
set JAVA_HOME=C:\Program Files\Android\Android Studio\jbr
gradlew assembleRelease
adb install -r app\build\outputs\apk\release\app-arm64-v8a-release.apk
```
One APK per CPU type is built: `arm64-v8a` for phones and most TVs, `x86_64` for the emulator.
Release builds are currently signed with the debug key; switch to a real release key before sharing.

To open a specific video straight away (handy for testing):
```
adb shell am start -n com.james.ytbrowser/.MainActivity -d "https://m.youtube.com/watch?v=VIDEO_ID"
```

## Notes
- `androidResources.ignoreAssetsPattern` is overridden so asset folders starting with `_` are packaged.
- Logcat tag: `YTBrowser`.
- The pop-out fix depends on how YouTube's player currently detects picture-in-picture. If pausing
  comes back after a YouTube update, the helper needs updating to match.
- uBlock Origin is GPLv3. Distributing the app with it bundled means sharing this source under GPLv3.
