package com.keepmusic.playing;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

public final class ModuleMain extends XposedModule {
    private static final String TAG = "KMP";

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        log("Loaded in " + param.getProcessName()
                + ", system_server=" + param.isSystemServer());
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!param.isFirstPackage()) {
            return;
        }
        SharedPreferences preferences = remotePreferences();
        if (preferences == null || !HookConfig.from(preferences).protects(param.getPackageName())) {
            return;
        }
        Context context = AppHooks.currentContext(param.getPackageName());
        if (context == null) {
            log("Application context unavailable for " + param.getPackageName());
            return;
        }
        AppHooks.install(this, param.getClassLoader(), context,
                param.getPackageName(), preferences);
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        SharedPreferences preferences = remotePreferences();
        if (preferences == null) {
            return;
        }
        Context context = AppHooks.currentContext(null);
        if (context == null) {
            log("System context unavailable");
            return;
        }
        SystemHooks.install(this, param.getClassLoader(), context, preferences);
    }

    private SharedPreferences remotePreferences() {
        try {
            return getRemotePreferences(ModuleConfig.PREFS);
        } catch (Throwable error) {
            log("Remote preferences unavailable: " + error);
            return null;
        }
    }

    private void log(String message) {
        Log.i(TAG, message);
        try {
            log(Log.INFO, TAG, message);
        } catch (Throwable ignored) {
        }
    }
}
