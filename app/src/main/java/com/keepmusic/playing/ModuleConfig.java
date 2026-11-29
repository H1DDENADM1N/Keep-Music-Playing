package com.keepmusic.playing;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public final class ModuleConfig {
    public static final String PREFS = "keep_music_playing";

    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_PACKAGES = "packages";
    public static final String KEY_MODE = "mode";
    public static final String KEY_CALL_POLICY = "call_policy";
    public static final String KEY_LOWER_PLAYBACK = "lower_playback";
    public static final String KEY_LOWER_RECORDING = "lower_recording";
    public static final String KEY_ATTENUATION = "attenuation";
    public static final String KEY_COUNT_PROTECTED = "count_protected";

    public static final int MODE_COEXIST = 0;
    public static final int MODE_EXCLUSIVE = 1;
    public static final int MODE_EXPERIMENTAL_MUTE = 2;

    public static final int CALLS_FIRST = 0;
    public static final int CALLS_VOIP_ENHANCED = 1;
    public static final int CALLS_EXPERIMENTAL = 2;

    public boolean enabled = true;
    public final Set<String> packages = new HashSet<>();
    public int mode = MODE_COEXIST;
    public int callPolicy = CALLS_FIRST;
    public boolean lowerOnOtherPlayback;
    public boolean lowerOnOtherRecording;
    public int attenuationPercent;
    public boolean countOtherProtected;

    public static ModuleConfig load(Context context) {
        SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        ModuleConfig config = new ModuleConfig();
        config.enabled = preferences.getBoolean(KEY_ENABLED, true);
        config.packages.addAll(preferences.getStringSet(KEY_PACKAGES, Collections.emptySet()));
        config.mode = preferences.getInt(KEY_MODE, MODE_COEXIST);
        config.callPolicy = preferences.getInt(KEY_CALL_POLICY, CALLS_FIRST);
        config.lowerOnOtherPlayback = preferences.getBoolean(KEY_LOWER_PLAYBACK, false);
        config.lowerOnOtherRecording = preferences.getBoolean(KEY_LOWER_RECORDING, false);
        config.attenuationPercent = preferences.getInt(KEY_ATTENUATION, 0);
        config.countOtherProtected = preferences.getBoolean(KEY_COUNT_PROTECTED, false);
        return config;
    }

    public void save(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_ENABLED, enabled)
                .putStringSet(KEY_PACKAGES, new HashSet<>(packages))
                .putInt(KEY_MODE, mode)
                .putInt(KEY_CALL_POLICY, callPolicy)
                .putBoolean(KEY_LOWER_PLAYBACK, lowerOnOtherPlayback)
                .putBoolean(KEY_LOWER_RECORDING, lowerOnOtherRecording)
                .putInt(KEY_ATTENUATION, attenuationPercent)
                .putBoolean(KEY_COUNT_PROTECTED, countOtherProtected)
                .apply();
    }

    public boolean protects(String packageName, int uid) {
        return enabled && packageName != null && packages.contains(packageName) && uid > 0;
    }
}
