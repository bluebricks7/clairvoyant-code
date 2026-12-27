# OkHttp and ML Kit ship their own consumer rules. Keep Meta SDK classes used through reflection.
-keep class com.meta.wearable.** { *; }
-dontwarn com.meta.wearable.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
# Vosk ("Hey Claude") calls its native library through JNA, which finds classes by reflection.
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { public *; }
-keep class org.vosk.** { *; }
-dontwarn java.awt.**
