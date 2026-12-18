# SoftseedKotlin ProGuard / R8 rules (release build, isMinifyEnabled = true)
#
# The rendering pipeline uses AGSL RuntimeShader objects compiled from string
# constants at runtime; there is no JNI, no reflection, and no dynamically
# loaded class. Android framework JSON (org.json) and Compose ship their own
# consumer rules, so only trace readability needs preserving here.

# Keep source file names and line numbers for readable crash stack traces.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Native methods are not used (no NDK). Suppress notes about missing classes
# from optional dependencies if any are pulled transitively.
-dontwarn org.jetbrains.annotations.**
