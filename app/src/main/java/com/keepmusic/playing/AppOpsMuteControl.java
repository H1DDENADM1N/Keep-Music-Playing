package com.keepmusic.playing;

import android.app.AppOpsManager;
import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

final class AppOpsMuteControl {
    private static final String TAG = "KMP-System";
    private static final File STATE_FILE =
            new File("/data/system/kmp_competitor_mute_uids");
    private static final int MODE_ALLOWED = 0;
    private static final int MODE_IGNORED = 1;

    private final Context context;
    private final Set<Integer> mutedUids = new HashSet<>();
    private AppOpsManager appOps;
    private Method setUidMode;
    private int opPlayAudio;
    private boolean initialized;
    private boolean unavailable;
    private boolean recovered;
    private boolean recoveryFailureReported;

    AppOpsMuteControl(Context context) {
        this.context = context;
    }

    synchronized void recover() {
        try {
            if (!initialize() || recovered) {
                return;
            }
            recovered = true;
            Set<Integer> stored = readStoredUids();
            if (stored.isEmpty()) {
                return;
            }
            boolean restored = true;
            for (int uid : stored) {
                if (setMode(uid, MODE_ALLOWED)) {
                    log("Restored stale muted uid=" + uid);
                } else {
                    restored = false;
                }
            }
            if (restored) {
                persist();
            } else {
                recovered = false;
            }
        } catch (Throwable error) {
            if (!recoveryFailureReported) {
                recoveryFailureReported = true;
                log("AppOps recovery failed: " + error);
            }
        }
    }

    synchronized boolean mute(int uid) {
        if (uid < 10000 || !initialize()) {
            return false;
        }
        if (!setMode(uid, MODE_IGNORED)) {
            return false;
        }
        if (mutedUids.add(uid)) {
            persist();
            log("Competitor audio muted: uid=" + uid);
        }
        return true;
    }

    synchronized void restoreExcept(Set<Integer> playingUids) {
        restoreMuted(uid -> !playingUids.contains(uid));
    }

    synchronized void restoreAll() {
        restoreMuted(uid -> true);
    }

    synchronized boolean hasMutedUids() {
        return !mutedUids.isEmpty();
    }

    private void restoreMuted(java.util.function.Predicate<Integer> shouldRestore) {
        if (mutedUids.isEmpty() || !initialize()) {
            return;
        }
        boolean changed = false;
        Iterator<Integer> iterator = mutedUids.iterator();
        while (iterator.hasNext()) {
            int uid = iterator.next();
            if (!shouldRestore.test(uid)) {
                continue;
            }
            if (setMode(uid, MODE_ALLOWED)) {
                iterator.remove();
                changed = true;
                log("Competitor audio restored: uid=" + uid);
            }
        }
        if (changed) {
            persist();
        }
    }

    private boolean initialize() {
        if (unavailable) {
            return false;
        }
        if (appOps == null) {
            appOps = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
            if (appOps == null) {
                return false;
            }
        }
        if (initialized) {
            return true;
        }
        initialized = true;
        try {
            opPlayAudio = AppOpsManager.class.getField("OP_PLAY_AUDIO").getInt(null);
            setUidMode = AppOpsManager.class.getMethod(
                    "setUidMode", int.class, int.class, int.class);
            setUidMode.setAccessible(true);
            log("AppOps audio mute ready");
        } catch (Throwable error) {
            unavailable = true;
            log("AppOps audio mute unavailable: " + error);
        }
        return !unavailable;
    }

    private boolean setMode(int uid, int mode) {
        try {
            setUidMode.invoke(appOps, opPlayAudio, uid, mode);
            return true;
        } catch (Throwable error) {
            log("AppOps audio mode failed: uid=" + uid + " mode=" + mode + ": " + error);
            return false;
        }
    }

    private void persist() {
        try {
            if (mutedUids.isEmpty()) {
                if (STATE_FILE.exists() && !STATE_FILE.delete()) {
                    throw new java.io.IOException("Cannot delete " + STATE_FILE);
                }
                return;
            }
            StringBuilder text = new StringBuilder();
            for (int uid : mutedUids) {
                text.append(uid).append('\n');
            }
            File temp = new File(STATE_FILE.getPath() + ".tmp");
            try (FileOutputStream output = new FileOutputStream(temp)) {
                output.write(text.toString().getBytes(StandardCharsets.US_ASCII));
                output.getFD().sync();
            }
            if (STATE_FILE.exists() && !STATE_FILE.delete()) {
                throw new java.io.IOException("Cannot replace " + STATE_FILE);
            }
            if (!temp.renameTo(STATE_FILE)) {
                throw new java.io.IOException("Cannot rename " + temp);
            }
        } catch (Throwable error) {
            log("AppOps mute state save failed: " + error);
        }
    }

    private Set<Integer> readStoredUids() throws Exception {
        Set<Integer> result = new HashSet<>();
        if (!STATE_FILE.isFile()) {
            return result;
        }
        byte[] buffer = new byte[4096];
        int count;
        try (FileInputStream input = new FileInputStream(STATE_FILE)) {
            count = input.read(buffer);
        }
        if (count <= 0) {
            return result;
        }
        String text = new String(buffer, 0, count, StandardCharsets.US_ASCII);
        for (String value : text.split("\\s+")) {
            if (value.isEmpty()) {
                continue;
            }
            int uid = Integer.parseInt(value);
            if (uid >= 10000) {
                result.add(uid);
            }
        }
        return result;
    }

    private static void log(String message) {
        Log.i(TAG, message);
    }
}
