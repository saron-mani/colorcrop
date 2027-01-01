# colorCrop ProGuard / R8 rules (release build, isMinifyEnabled = true)
#
# The rendering pipeline uses AGSL RuntimeShader objects compiled from string
# constants at runtime; there is no JNI, no reflection, and no dynamically
# loaded class. Android framework JSON (org.json) and Compose ship their own
# consumer rules, so only trace readability and exporter/model metadata need
# preserving here.

# Keep source file names and line numbers for readable crash stack traces.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Native methods are not used (no NDK). Suppress notes about missing classes
# from optional dependencies if any are pulled transitively.
-dontwarn org.jetbrains.annotations.**

# Keep AGSL hardware video exporter and export/session metadata classes clean under R8.
-keep class app.colorcrop.editor.engine.video.AgslVideoExporter { *; }
-keep class app.colorcrop.editor.engine.video.AgslVideoExporter$* { *; }
-keep class app.colorcrop.editor.engine.video.VideoExportConfig { *; }
-keep class app.colorcrop.editor.engine.video.VideoExportConfig$* { *; }
-keep class app.colorcrop.editor.engine.video.VideoSessionMeta { *; }
-keep class app.colorcrop.editor.engine.video.VideoMediaInfo { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod
