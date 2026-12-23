# SDK keep rules for MuseTrustManager, MuseOpusNative, and MuseWakeWordNative are bundled in
# the muse-gadget-android AAR consumer-rules.pro files. Add app-specific rules here if needed.

# libchibi_wakeword.so binds to these by name (Java_jp_nuits_echomuse_wakeword_ChibiWakeWordNative_*).
-keep class jp.nuits.echomuse.wakeword.ChibiWakeWordNative {
    native <methods>;
}

# libchibi_tts.so likewise (Java_jp_nuits_echomuse_tts_ChibiTtsNative_*).
-keep class jp.nuits.echomuse.tts.ChibiTtsNative {
    native <methods>;
}
