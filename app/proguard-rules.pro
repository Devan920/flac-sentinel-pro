# FLAC Sentinel Pro - Production R8 / ProGuard Rules

# 1. Preserve all JNI external method names, signatures, and bridges
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class com.flacsentinel.pro.core.jni.** { *; }
-keepclassmembers class com.flacsentinel.pro.core.jni.NativeAudioBridge {
    *;
}

# 2. Preserve C++ JNI reflection targets (FindClass, GetFieldID, GetMethodID, GetStaticFieldID, NewObject)
-keep class com.flacsentinel.pro.core.model.** { *; }
-keepclassmembers enum com.flacsentinel.pro.core.model.AuditVerdict {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    *;
}
-keepclassmembers class com.flacsentinel.pro.core.model.AuditResult {
    <init>(...);
    <fields>;
}
-keepclassmembers class com.flacsentinel.pro.core.model.TrackMetadata {
    <init>(...);
    <fields>;
}

# 3. Preserve Room Database, Entities, DAOs, and Bundled SQLite Driver
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class com.flacsentinel.pro.data.local.** { *; }
-keep @androidx.room.Dao interface com.flacsentinel.pro.data.local.** { *; }
-keep class com.flacsentinel.pro.data.local.** { *; }
-keep class androidx.sqlite.driver.bundled.** { *; }

# 4. Preserve Kotlinx Serialization & Domain DTOs
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-keep,includedescriptorclasses class com.flacsentinel.pro.domain.**$$serializer { *; }
-keepclassmembers class com.flacsentinel.pro.domain.** {
    *** Companion;
}
-keep class com.flacsentinel.pro.domain.GitHubReleaseDto** { *; }
-keep class com.flacsentinel.pro.domain.GitHubAssetDto** { *; }
-keep class com.flacsentinel.pro.domain.** { *; }
-dontwarn kotlinx.serialization.**

# 5. Preserve Foreground Services, Media3 MediaSessionService & Broadcast Receivers
-keep class * extends androidx.media3.session.MediaSessionService { *; }
-keep class * extends android.app.Service { *; }
-keep class * extends android.content.BroadcastReceiver { *; }
-keep class com.flacsentinel.pro.service.** { *; }
-keep class androidx.media3.** { *; }

# 6. Preserve Coil ImageLoader, OkHttp & Network TLS Helpers
-keep class coil.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.**

# 7. Strip verbose debug/verbose logs in Release builds while keeping Log.e / Log.w error logging
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
