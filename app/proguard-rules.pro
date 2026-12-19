# Production ProGuard / R8 Rules for PDF Scan (com.pdfscan.borok)
# Uses proguard-android-optimize.txt for full shrinking, optimization, and obfuscation.
# Broad wildcard keep rules have been replaced with targeted reflection/JNI rules only.

# Preserve line numbers and anonymized source file attribute for Play Console deobfuscation
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Preserve Kotlin/Java metadata required for reflection-based serializers, annotations & Room
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# ---------------------------------------------------------------------------
# Room Database (consumer rules handle most members; keep DB constructors)
# ---------------------------------------------------------------------------
-keep class * extends androidx.room.RoomDatabase {
    <init>();
}
-keep @androidx.room.Entity class * {
    <init>(...);
}
-dontwarn androidx.room.paging.**

# ---------------------------------------------------------------------------
# Apache PDFBox-Android & BouncyCastle (targeted reflection rules only)
# ---------------------------------------------------------------------------
-keep class com.tom_roush.pdfbox.android.PDFBoxResourceLoader { *; }
-keep class * extends com.tom_roush.pdfbox.pdmodel.encryption.SecurityHandler {
    <init>(...);
}
-keep class com.tom_roush.pdfbox.pdmodel.encryption.StandardSecurityHandler { *; }
-keep class com.tom_roush.pdfbox.pdmodel.encryption.PublicKeySecurityHandler { *; }
-keep class org.bouncycastle.jce.provider.BouncyCastleProvider { *; }
-keep class org.bouncycastle.jcajce.provider.** {
    public <init>(...);
}
-keepclassmembers class org.bouncycastle.** {
    public static ** INSTANCE;
}
-dontwarn com.tom_roush.pdfbox.**
-dontwarn com.tom_roush.fontbox.**
-dontwarn com.tom_roush.harmony.**
-dontwarn org.bouncycastle.**
-dontwarn javax.imageio.**
-dontwarn java.awt.**
-dontwarn org.apache.commons.logging.**

# ---------------------------------------------------------------------------
# Google ML Kit (on-device Latin & Devanagari OCR)
# Consumer ProGuard rules ship inside ML Kit AARs; keep only minimal JNI/options safety.
# ---------------------------------------------------------------------------
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**
-dontwarn com.google.android.odml.**
-dontwarn javax.annotation.**

# ---------------------------------------------------------------------------
# CameraX & AndroidX DataStore
# Consumer ProGuard rules ship inside CameraX and DataStore AARs.
# ---------------------------------------------------------------------------
-dontwarn androidx.camera.**
-dontwarn com.google.errorprone.annotations.**
