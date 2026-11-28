# The page calls these by name through window.fully
-keepclassmembers class app.gecko.kiosk.FullyBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes *Annotation*
-keep class ai.onnxruntime.** { *; }
