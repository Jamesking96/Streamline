# YouTubeBrowser

Android app that only loads YouTube, built on GeckoView with uBlock Origin bundled in.

## Versions
- GeckoView 162, AGP 9.5.3, Gradle 9.6.0, Kotlin 2.4.21 (AGP built-in Kotlin)
- compileSdk 37.2 (needed by GeckoView 162), targetSdk 36, minSdk 26
- uBlock Origin 1.77.4 (Firefox build) unzipped in `app/src/main/assets/ublock/`

## Build and run
```
set JAVA_HOME=C:\Program Files\Android\Android Studio\jbr
gradlew assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```
Or open the folder in Android Studio and press Run.

## Notes
- uBlock Origin settings: long-press the app icon and choose "uBlock settings".
- `androidResources.ignoreAssetsPattern` is overridden so uBO's `_locales` folder is packaged;
  without it the extension fails to load.
- Logcat tag: `YTBrowser` ("uBlock Origin ready: x.y.z" on start).
- To update uBO: download the new `uBlock0_<ver>.firefox.signed.xpi`, unzip it over `assets/ublock/`.
