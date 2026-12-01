# --- sherpa-onnx / piper-phonemize -----------------------------------------
# The native code reads and writes Kotlin config/result objects by field name
# via JNI, so neither the classes nor their members may be renamed or removed.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class com.github.csukuangfj.piper.phonemize.** { *; }

# --- PdfBox-Android ---------------------------------------------------------
# Optional JPEG2000 decoder is not bundled; text extraction never needs it.
-dontwarn com.gemalto.jp2.**
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-keep class com.tom_roush.harmony.** { *; }

# --- commons-compress -------------------------------------------------------
# Only the tar + bzip2 code paths are used; other codecs reference optional libs.
-dontwarn org.apache.commons.compress.**
-dontwarn org.brotli.dec.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.tukaani.xz.**
-dontwarn org.objectweb.asm.**
-dontwarn org.osgi.**
