package com.keepmusic.playing;

import android.content.SharedPreferences;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;

import io.github.libxposed.api.XposedModule;

public final class HookConfig {
    private volatile boolean enabled;
    private volatile Set<String> packages;
    private volatile int mode;
    private volatile int callPolicy;
    private volatile boolean lowerOnOtherPlayback;
    private volatile boolean lowerOnOtherRecording;
    private volatile int attenuationPercent;
    private volatile boolean countOtherProtected;

    private HookConfig(SharedPreferences preferences) {
        this.enabled = preferences.getBoolean(ModuleConfig.KEY_ENABLED, true);
        this.packages = new HashSet<>(preferences.getStringSet(
                ModuleConfig.KEY_PACKAGES, Collections.emptySet()));
        this.mode = preferences.getInt(ModuleConfig.KEY_MODE, ModuleConfig.MODE_COEXIST);
        this.callPolicy = preferences.getInt(
                ModuleConfig.KEY_CALL_POLICY, ModuleConfig.CALLS_FIRST);
        this.lowerOnOtherPlayback = preferences.getBoolean(
                ModuleConfig.KEY_LOWER_PLAYBACK, false);
        this.lowerOnOtherRecording = preferences.getBoolean(
                ModuleConfig.KEY_LOWER_RECORDING, false);
        this.attenuationPercent = preferences.getInt(ModuleConfig.KEY_ATTENUATION, 0);
        this.countOtherProtected = preferences.getBoolean(
                ModuleConfig.KEY_COUNT_PROTECTED, false);
    }

    public static HookConfig from(SharedPreferences preferences) {
        return new HookConfig(preferences);
    }

    public void refresh(XposedModule module) {
        Properties values = RemoteConfigStore.read(module);
        if (values == null) {
            return;
        }
        try {
            boolean nextEnabled = Boolean.parseBoolean(values.getProperty(
                    ModuleConfig.KEY_ENABLED, Boolean.toString(enabled)));
            String packageList = values.getProperty(ModuleConfig.KEY_PACKAGES, "");
            Set<String> nextPackages = packageList.isEmpty() ? Collections.emptySet()
                    : Collections.unmodifiableSet(new HashSet<>(
                            Arrays.asList(packageList.split("\n"))));
            int nextMode = Integer.parseInt(values.getProperty(
                    ModuleConfig.KEY_MODE, Integer.toString(mode)));
            int nextCallPolicy = Integer.parseInt(values.getProperty(
                    ModuleConfig.KEY_CALL_POLICY, Integer.toString(callPolicy)));
            boolean nextLowerPlayback = Boolean.parseBoolean(values.getProperty(
                    ModuleConfig.KEY_LOWER_PLAYBACK,
                    Boolean.toString(lowerOnOtherPlayback)));
            boolean nextLowerRecording = Boolean.parseBoolean(values.getProperty(
                    ModuleConfig.KEY_LOWER_RECORDING,
                    Boolean.toString(lowerOnOtherRecording)));
            int nextAttenuation = Integer.parseInt(values.getProperty(
                    ModuleConfig.KEY_ATTENUATION, Integer.toString(attenuationPercent)));
            boolean nextCountProtected = Boolean.parseBoolean(values.getProperty(
                    ModuleConfig.KEY_COUNT_PROTECTED,
                    Boolean.toString(countOtherProtected)));

            enabled = nextEnabled;
            packages = nextPackages;
            mode = nextMode;
            callPolicy = nextCallPolicy;
            lowerOnOtherPlayback = nextLowerPlayback;
            lowerOnOtherRecording = nextLowerRecording;
            attenuationPercent = nextAttenuation;
            countOtherProtected = nextCountProtected;
        } catch (RuntimeException ignored) {
        }
    }

    public boolean enabled() {
        return enabled;
    }

    public Set<String> packages() {
        return packages;
    }

    public boolean protects(String packageName) {
        return enabled && packageName != null && packages.contains(packageName);
    }

    public int mode() {
        return mode;
    }

    public int callPolicy() {
        return callPolicy;
    }

    public boolean lowerOnOtherPlayback() {
        return lowerOnOtherPlayback;
    }

    public boolean lowerOnOtherRecording() {
        return lowerOnOtherRecording;
    }

    public int attenuationPercent() {
        return Math.max(0, Math.min(100, attenuationPercent));
    }

    public boolean countOtherProtected() {
        return countOtherProtected;
    }
}
