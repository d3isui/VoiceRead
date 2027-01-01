-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class ai.onnxruntime.** { *; }
-keep class com.voiceread.tts.** { *; }
-keep interface com.voiceread.tts.** { *; }
-keepclassmembers class * implements com.voiceread.tts.NativeChunkCallback {
    public boolean onAudioChunk(float[]);
}
-keep class com.voiceread.purify.** { *; }
-dontwarn com.k2fsa.sherpa.onnx.**
# English fork: PdfBox-Android, for reading PDF books. It names some of its classes in resource
# files, and refers to optional libraries (JPEG 2000 pictures) the app does not carry.
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-dontwarn com.tom_roush.**
-dontwarn com.gemalto.jp2.**
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**
-dontwarn ai.onnxruntime.**
