# Streamline

An Android app for watching YouTube without ads. It's a small browser that only opens YouTube,
built on Mozilla's GeckoView engine with [uBlock Origin](https://github.com/gorhill/uBlock) built in.
Phone first; Android TV support is planned.

## Features
- **YouTube only:** links to other sites open in your normal browser instead.
- **uBlock Origin built in:** installed on first launch, and on every start the app checks uBO's
  GitHub releases and installs newer versions (applied on the following start).
- **Rotate to full screen:** turn the phone sideways on a video to go full screen; upright to leave.
- **Pull down to go back:** at the top of a page, pull down and release (off on Shorts and in full screen).
- **Pop-out player:** press Home while a video plays and it shrinks into a floating window you can
  move and resize, with play/pause, skip and expand buttons.
- **uBlock Origin settings:** long-press the app icon and choose "uBlock settings".

## Versions
- GeckoView 162, AGP 9.5.3, Gradle 9.6.0, Kotlin 2.4.21 (AGP built-in Kotlin)
- compileSdk 37.2 (needed by GeckoView 162), targetSdk 36, minSdk 26
- Bundled fallback: uBlock Origin 1.77.4 (`app/src/main/assets/ublock.xpi`, signed Firefox build)

## Build and install
```
set JAVA_HOME=C:\Program Files\Android\Android Studio\jbr
gradlew assembleRelease
adb install -r app\build\outputs\apk\release\app-arm64-v8a-release.apk
```
One APK per CPU type is built: `arm64-v8a` for phones and most TVs, `x86_64` for the emulator.
Release builds are currently signed with the debug key; switch to a real release key before sharing.

## Notes
- `androidResources.ignoreAssetsPattern` is overridden so asset folders starting with `_` are packaged.
- Logcat tag: `YTBrowser`.
- `app/src/main/assets/helper/` is the app's own small extension. It lets the app ask the YouTube
  page to go full screen (used by rotate-to-fullscreen and the pop-out player).
- uBlock Origin is GPLv3. Distributing the app with it bundled means sharing this source under GPLv3.
