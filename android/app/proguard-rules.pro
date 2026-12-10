# OkHttp and ML Kit ship their own consumer rules. Keep Meta SDK classes used through reflection.
-keep class com.meta.wearable.** { *; }
-dontwarn com.meta.wearable.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
