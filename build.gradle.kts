plugins {
    // AGP 9 has Kotlin support built in, so the app module doesn't apply a Kotlin plugin.
    id("com.android.application") version "9.5.3" apply false
    // Not applied - just puts a newer Kotlin compiler on the build classpath for AGP's built-in
    // Kotlin to use. GeckoView ships with Kotlin 2.4 metadata, which the default 2.2 compiler can't read.
    id("org.jetbrains.kotlin.android") version "2.4.21" apply false
}
