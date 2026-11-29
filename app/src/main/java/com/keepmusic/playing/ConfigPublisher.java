package com.keepmusic.playing;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

public final class ConfigPublisher {
    private static XposedService service;
    private static boolean registered;

    private ConfigPublisher() {
    }

    public static void register() {
        if (registered) {
            return;
        }
        registered = true;
        XposedServiceHelper.registerListener(new XposedServiceHelper.OnServiceListener() {
            @Override
            public void onServiceBind(XposedService bound) {
                service = bound;
            }

            @Override
            public void onServiceDied(XposedService dead) {
                if (service == dead) {
                    service = null;
                }
            }
        });
    }

    public static boolean isConnected() {
        return service != null;
    }

    public static void publish(Context context, ModuleConfig config) {
        config.save(context);
        XposedService current = service;
        if (current == null) {
            return;
        }
        SharedPreferences preferences = current.getRemotePreferences(ModuleConfig.PREFS);
        preferences.edit()
                .putBoolean(ModuleConfig.KEY_ENABLED, config.enabled)
                .putStringSet(ModuleConfig.KEY_PACKAGES, new HashSet<>(config.packages))
                .putInt(ModuleConfig.KEY_MODE, config.mode)
                .putInt(ModuleConfig.KEY_CALL_POLICY, config.callPolicy)
                .putBoolean(ModuleConfig.KEY_LOWER_PLAYBACK, config.lowerOnOtherPlayback)
                .putBoolean(ModuleConfig.KEY_LOWER_RECORDING, config.lowerOnOtherRecording)
                .putInt(ModuleConfig.KEY_ATTENUATION, config.attenuationPercent)
                .putBoolean(ModuleConfig.KEY_COUNT_PROTECTED, config.countOtherProtected)
                .apply();
        RemoteConfigStore.publish(current, config);
    }

    public static void requestScope(Set<String> packages, XposedService.OnScopeEventListener callback) {
        XposedService current = service;
        if (current == null) {
            callback.onScopeRequestFailed("LSPosed 服务未连接，请重新打开模块界面。");
            return;
        }
        current.requestScope(new ArrayList<>(packages), callback);
    }
}
