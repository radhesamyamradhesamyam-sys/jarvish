# Jarvish ProGuard / R8 Keep Rules

# Keep line numbers for clean release stack traces
-keepattributes SourceFile,LineNumberTable

# Keep Android Services declared in AndroidManifest.xml
-keep class com.example.services.JarvishCoreService { *; }
-keep class com.example.services.JarvishScreenCaptureService { *; }
-keep class com.example.services.JarvishFloatingOverlayService { *; }
-keep class com.example.services.JarvishAccessibilityService { *; }
-keep class com.example.services.JarvishServiceBridge { *; }
-keep class com.example.background.** { *; }
-keep class com.example.automation.** { *; }

# Keep Room Database entities, DAOs, and generated implementations
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }

# Keep DataStore and Kotlin Coroutines safely
-dontwarn kotlinx.coroutines.**
-dontwarn androidx.datastore.**

# Keep Voice, Settings, JNI Binary Bridge & Hybrid Brain controllers
-keep class com.example.UshaBinaryBridge { *; }
-keep class com.example.UshaLearningAndServer { *; }
-keep class com.example.LearnedSkill { *; }
-keep class com.example.UshaSettingsManager { *; }
-keep class com.example.UshaSystemPermissions { *; }
-keep class com.example.voice.** { *; }
-keep class com.example.ai.** { *; }
