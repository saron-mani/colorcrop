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

# Video engine: Media3 GlEffect / Transformer entry points are invoked through
# AAR callbacks, and the shader pipeline classes must survive release minify.
-keep class app.colorcrop.editor.engine.video.ColorCropVideoGlEffect { *; }
-keep class app.colorcrop.editor.engine.video.ColorCropVideoGlEffect$* { *; }
-keep class app.colorcrop.editor.engine.video.VideoShaderSource { *; }
-keep class app.colorcrop.editor.engine.video.VideoSnapshotHolder { *; }
-keep class app.colorcrop.editor.engine.video.VideoExporter { *; }
-keep class app.colorcrop.editor.engine.video.VideoExporter$* { *; }
-keep class app.colorcrop.editor.engine.video.VideoFrameSnapshot { *; }
-keep class app.colorcrop.editor.engine.video.VideoExportConfig { *; }
-keep class app.colorcrop.editor.engine.video.VideoExportConfig$* { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod
