# Production ProGuard / R8 Rules for PDF Scan
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Apache PDFBox-Android & BouncyCastle encryption support
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-keep class com.tom_roush.harmony.** { *; }
-dontwarn com.tom_roush.pdfbox.**
-dontwarn com.tom_roush.fontbox.**
-dontwarn org.bouncycastle.**

# Google ML Kit Document Scanner & Text Recognition (Latin + Devanagari)
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_** { *; }
-dontwarn com.google.mlkit.**

# Room Database entities and DAOs
-keep class com.example.data.local.** { *; }
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-dontwarn androidx.room.paging.**

# CameraX implementation classes
-keep class androidx.camera.** { *; }
