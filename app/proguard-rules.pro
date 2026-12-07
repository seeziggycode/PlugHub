# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.plughub.**$$serializer { *; }
-keepclassmembers class com.plughub.** { *** Companion; }
-keepclasseswithmembers class com.plughub.** { kotlinx.serialization.KSerializer serializer(...); }

# Tink
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
# OkHttp
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
