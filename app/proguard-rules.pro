# ==============================================================================
# O.M.N.I.S. APEX v4.5.0-GA — Production R8 / ProGuard Configuration (P2b)
# Minimal targeted keep rules for R8 shrinking, obfuscation & release safety.
# ==============================================================================

# Preserve stack trace metadata and runtime annotations
-keepattributes SourceFile,LineNumberTable,*Annotation*,InnerClasses,Signature,RuntimeVisibleAnnotations,AnnotationDefault
-renamesourcefileattribute SourceFile

# Required by Moshi KotlinJsonAdapterFactory reflection
-keep class kotlin.Metadata { *; }

# Keep BuildConfig constants referenced dynamically (if any)
-keep class com.example.BuildConfig {
    public static final <fields>;
}

# Keep Retrofit API interfaces & HTTP method signatures
-keep interface com.example.**Service { *; }
-keep interface com.example.**Api { *; }
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}

# Keep Moshi DTO contracts (targeted — no blanket com.example.api.** wildcard)
-keep @com.squareup.moshi.JsonClass class com.example.** { *; }
-keepclassmembers class * {
    @com.squareup.moshi.Json <fields>;
    @com.squareup.moshi.FromJson <methods>;
    @com.squareup.moshi.ToJson <methods>;
}
-keep class com.example.api.ToolCallSpec { *; }
-keep class com.example.api.ExecutionPlanStep { *; }
-keep class com.example.api.HybridOmnisResponse { *; }
-keep class com.example.api.ComparisonResult { *; }

# Keep Gson @SerializedName fields if referenced by transitive libs
-keepclassmembers,allowshrinking,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# Keep kotlinx.serialization serializers & Navigation Compose type-safe routes
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.example.**$$serializer { *; }
-keepclasseswithmembers class com.example.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep enum navigation keys & Credential Manager / Google Identity / Biometric SDKs
-keep class com.example.ui.OmnisTab { *; }
-keep class androidx.credentials.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }
-keep class androidx.biometric.** { *; }

# Keep Room entities/DAOs, TypeConverters and SQLCipher 4.9.0 JNI bindings
-keep class net.zetetic.database.sqlcipher.** { *; }
-keepclasseswithmembers class net.zetetic.** {
    native <methods>;
}
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keepclassmembers class * {
    @androidx.room.TypeConverter <methods>;
}
-dontwarn androidx.room.paging.**

# Keep WorkManager reflection entrypoints
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class androidx.work.** { *; }

# Third-party optional warnings
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn retrofit2.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn com.google.j2objc.annotations.**
-dontwarn javax.annotation.**
