# Keep Room entities & DAOs
-keep class com.tinyflow.app.data.** { *; }

# Keep TinyASR JNI methods
-keepclasseswithmembernames class com.tinyflow.app.asr.TinyAsrEngine {
    native <methods>;
}
