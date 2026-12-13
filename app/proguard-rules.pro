# PdfBox-Android ships its own consumer rules. These cover what it and Bouncy Castle
# load by name at run time, and optional parts this app doesn't use.
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.bouncycastle.jce.provider.** { *; }
-dontwarn com.gemalto.jp2.**
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**

# OCR engine: the native code finds these classes, fields and methods by name.
-keep class com.googlecode.tesseract.android.** { *; }
-keep class com.googlecode.leptonica.android.** { *; }
-dontwarn androidx.annotation.**
