# NTaudio Update R8 / ProGuard Rules (Android 9+)
-keep class com.ntaudio.updater.receiver.** { *; }
-keep class com.ntaudio.updater.model.** { *; }
-keep class com.ntaudio.updater.voice.KatnissVoiceService { *; }

# Strip Android verbose/debug log calls if any remain from dependencies
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
