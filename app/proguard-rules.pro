# Keep MediaPipe Tasks Vision native JNI callbacks intact for Release builds
-keep class com.google.mediapipe.** { *; }
-dontwarn com.google.mediapipe.**
-keep class com.google.protobuf.** { *; }
-dontwarn com.google.protobuf.**

# Keep Jarvis AccessibilityService entry point
-keep class com.example.service.JarvisAccessibilityService { *; }
-keep class com.example.service.HandTrackingForegroundService { *; }
