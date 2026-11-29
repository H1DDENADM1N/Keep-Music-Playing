package com.keepmusic.playing;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.os.Binder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

public final class SystemHooks {
    private static final String TAG = "KMP-System";
    private static final int AUDIOFOCUS_REQUEST_FAILED = 0;
    private static final int AUDIOFOCUS_REQUEST_GRANTED = 1;
    private static final int AUDIOFOCUS_GAIN = 3;
    private static final int AUDIOFOCUS_FLAG_LOCK = 4;
    // Hidden AudioAttributes.USAGE_EMERGENCY.
    private static final int USAGE_EMERGENCY = 1000;
    private static final int USAGE_ACCESSIBILITY = 11;
    private static final long ENTER_DELAY_MS = 300;
    private static final long EXIT_DELAY_MS = 1000;
    private static final long POLL_MS = 1000;

    private final XposedModule module;
    private final Context context;
    private final SharedPreferences preferences;
    private final HookConfig config;
    private final AppOpsMuteControl appOpsMuteControl;
    private final Handler handler;
    private final Object uidLock = new Object();
    private final Map<Integer, String> targetUids = new HashMap<>();
    private final Set<Integer> attenuatedPlayers = new HashSet<>();

    private Method isPlaybackActiveForUid;
    private Method getActiveRecordings;
    private Method getApiRecordings;
    private boolean apiRecordingsUnavailable;
    private AudioManager audioManager;
    private Field playersField;
    private Field playerLockField;
    private Field multiFocusField;
    private Method updateMultiFocus;
    private volatile Object audioService;
    private volatile Object playbackMonitor;
    private volatile Object recordMonitor;
    private volatile Object mediaFocusControl;
    private volatile boolean multiFocusEnabledByModule;
    private volatile boolean polling;
    private volatile float appliedScale = 1f;
    private volatile long competitorSince;
    private volatile long emptySince;

    private final Runnable poller = new Runnable() {
        @Override
        public void run() {
            try {
                evaluateAttenuation();
                evaluateCompetitorMuting();
            } catch (Throwable error) {
                log("Poll failed: " + error);
            }
            if (polling) {
                handler.postDelayed(this, POLL_MS);
            }
        }
    };

    private final Runnable configTicker = new Runnable() {
        @Override
        public void run() {
            try {
                config.refresh(module);
                refreshConfig();
            } catch (Throwable error) {
                log("Config refresh failed: " + error);
            }
            handler.postDelayed(this, 2000);
        }
    };

    private final SharedPreferences.OnSharedPreferenceChangeListener preferenceListener;

    private SystemHooks(XposedModule module, Context context,
                        SharedPreferences preferences) {
        this.module = module;
        this.context = context;
        this.preferences = preferences;
        this.config = HookConfig.from(preferences);
        this.appOpsMuteControl = new AppOpsMuteControl(context);
        HandlerThread thread = new HandlerThread("KMP-System");
        thread.start();
        this.handler = new Handler(thread.getLooper());
        this.preferenceListener = (changed, key) ->
                handler.post(SystemHooks.this::refreshConfigSafely);
    }

    public static void install(XposedModule module, ClassLoader loader,
                               Context context, SharedPreferences preferences) {
        SystemHooks hooks = new SystemHooks(module, context, preferences);
        hooks.installInternal(loader);
    }

    private void installInternal(ClassLoader loader) {
        Class<?> mediaFocusControl = Reflect.findClass(
                "com.android.server.audio.MediaFocusControl", loader);
        Class<?> focusRequester = Reflect.findClass(
                "com.android.server.audio.FocusRequester", loader);
        Class<?> playbackMonitor = Reflect.findClass(
                "com.android.server.audio.PlaybackActivityMonitor", loader);
        Class<?> audioServiceType = Reflect.findClass(
                "com.android.server.audio.AudioService", loader);

        Method requestFocus = Reflect.findMethod(mediaFocusControl, "requestAudioFocus", 11);
        Method abandonFocus = Reflect.findMethod(mediaFocusControl, "abandonAudioFocus", 4);
        Method duckPlayers = Reflect.findMethod(playbackMonitor, "duckPlayers", 3);
        Method fadePlayers = Reflect.findMethod(playbackMonitor, "fadeOutPlayers", 2);
        Method muteForCall = Reflect.findMethod(playbackMonitor, "mutePlayersForCall", 1);
        Method playerEvent = Reflect.findMethod(playbackMonitor, "playerEvent", 4);
        Method releasePlayer = Reflect.findMethod(playbackMonitor, "releasePlayer", 2);
        Method recordingChanged = Reflect.findMethod(
                audioServiceType, "dispatchRecordingConfigChange", 1);

        if (requestFocus != null) {
            hook(requestFocus, this::onRequestFocus);
        }
        if (abandonFocus != null) {
            hook(abandonFocus, chain -> chain.proceed());
        }
        if (duckPlayers != null) {
            hook(duckPlayers, this::onDuckPlayers);
        }
        if (fadePlayers != null) {
            hook(fadePlayers, this::onFadePlayers);
        }
        if (muteForCall != null) {
            module.hook(muteForCall)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        if (config.callPolicy() == ModuleConfig.CALLS_EXPERIMENTAL) {
                            restoreTargetCallVolume(chain.getThisObject());
                        }
                        return result;
                    });
        }
        if (playerEvent != null) {
            module.hook(playerEvent)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        handler.post(SystemHooks.this::onAudioChanged);
                        return result;
                    });
        }
        if (releasePlayer != null) {
            module.hook(releasePlayer)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        int piid = (Integer) chain.getArg(0);
                        synchronized (attenuatedPlayers) {
                            attenuatedPlayers.remove(piid);
                        }
                        handler.post(SystemHooks.this::onAudioChanged);
                        return result;
                    });
        }
        if (recordingChanged != null) {
            module.hook(recordingChanged)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        handler.post(SystemHooks.this::onAudioChanged);
                        return result;
                    });
        }

        isPlaybackActiveForUid = Reflect.findMethod(playbackMonitor, "isPlaybackActiveForUid", 1);
        playersField = Reflect.findField(playbackMonitor, "mPlayers");
        playerLockField = Reflect.findField(playbackMonitor, "mPlayerLock");
        multiFocusField = Reflect.findField(mediaFocusControl, "mMultiAudioFocusEnabled");
        updateMultiFocus = Reflect.findMethod(mediaFocusControl, "updateMultiAudioFocus", 1);
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener);
        handler.post(this::refreshConfigSafely);
        handler.postDelayed(configTicker, 2000);
        log("Installed system hooks");
    }

    private Object onRequestFocus(XposedInterface.Chain chain) throws Throwable {
        if (!config.enabled()) {
            return chain.proceed();
        }
        Object[] args = chain.getArgs().toArray();
        int uid = Binder.getCallingUid();
        String packageName = (String) args[5];
        String targetPackage;
        synchronized (uidLock) {
            targetPackage = targetUids.get(uid);
        }
        boolean target = targetPackage != null && targetPackage.equals(packageName);
        if (target) {
            int hint = (Integer) args[1];
            if (hint != AUDIOFOCUS_GAIN) {
                args[1] = AUDIOFOCUS_GAIN;
            }
            if (usesExclusiveFocus()) {
                args[7] = ((Integer) args[7]) | AUDIOFOCUS_FLAG_LOCK;
            } else if (multiFocusField != null) {
                try {
                    multiFocusField.setBoolean(chain.getThisObject(), true);
                    multiFocusEnabledByModule = true;
                } catch (Throwable error) {
                    log("Unable to enable multi-focus: " + error);
                }
            }
        } else if (usesExclusiveFocus()
                && hasProtectedPlayback()
                && isMediaUsage((AudioAttributes) args[0])
                && uid >= 10000
                && !isExemptUsage((AudioAttributes) args[0])) {
            return AUDIOFOCUS_REQUEST_FAILED;
        }
        return chain.proceed(args);
    }

    private Object onDuckPlayers(XposedInterface.Chain chain) throws Throwable {
        if (isProtectedLoser(chain.getArg(1)) && shouldIgnoreFocusInterruption()) {
            return true;
        }
        return chain.proceed();
    }

    private Object onFadePlayers(XposedInterface.Chain chain) throws Throwable {
        if (isProtectedLoser(chain.getArg(1)) && shouldIgnoreFocusInterruption()) {
            return false;
        }
        return chain.proceed();
    }

    private boolean shouldIgnoreFocusInterruption() {
        return config.callPolicy() != ModuleConfig.CALLS_FIRST || !isCallActive();
    }

    private boolean isProtectedLoser(Object requester) {
        if (requester == null || !config.enabled()) {
            return false;
        }
        try {
            String packageName = (String) Reflect.call(requester, "getPackageName", 0,
                    new Class<?>[0]);
            int uid = (Integer) Reflect.call(requester, "getClientUid", 0, new Class<?>[0]);
            synchronized (uidLock) {
                return packageName != null && packageName.equals(targetUids.get(uid));
            }
        } catch (Throwable error) {
            return false;
        }
    }

    private void refreshConfigSafely() {
        try {
            refreshConfig();
        } catch (Throwable error) {
            log("Config apply failed: " + error);
        }
    }

    private void refreshConfig() {
        appOpsMuteControl.recover();
        synchronized (uidLock) {
            targetUids.clear();
            if (config.enabled()) {
                for (String packageName : config.packages()) {
                    try {
                        int uid = context.getPackageManager().getPackageUid(packageName, 0);
                        targetUids.put(uid, packageName);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }

        if (config.enabled() && config.mode() == ModuleConfig.MODE_COEXIST) {
            enableMultiFocus();
        } else if (!config.enabled()) {
            maybeDisableMultiFocus();
        }

        boolean attenuationActive = config.enabled()
                && config.attenuationPercent() > 0
                && (config.lowerOnOtherPlayback() || config.lowerOnOtherRecording());
        boolean muteOthers = config.enabled()
                && config.mode() == ModuleConfig.MODE_EXPERIMENTAL_MUTE;
        if (attenuationActive || muteOthers || appOpsMuteControl.hasMutedUids()) {
            startPolling();
        } else {
            stopPolling();
        }
        if (attenuationActive) {
            evaluateAttenuation();
        } else {
            restoreAttenuation();
        }
        if (muteOthers) {
            evaluateCompetitorMuting();
        } else {
            restoreCompetitorMuting();
        }
    }

    private void onAudioChanged() {
        try {
            evaluateAttenuation();
            evaluateCompetitorMuting();
            maybeDisableMultiFocus();
        } catch (Throwable error) {
            log("Audio event handling failed: " + error);
        }
    }

    private void enableMultiFocus() {
        try {
            Object service = getAudioService();
            Object controller = Reflect.get(service, "mMediaFocusControl");
            mediaFocusControl = controller;
            if (controller != null && multiFocusField != null) {
                multiFocusField.setBoolean(controller, true);
                multiFocusEnabledByModule = true;
            }
        } catch (Throwable error) {
            log("enableMultiFocus failed: " + error);
        }
    }

    private void maybeDisableMultiFocus() {
        if (!multiFocusEnabledByModule || config.enabled() || hasProtectedPlayback()) {
            return;
        }
        try {
            Object controller = mediaFocusControl != null
                    ? mediaFocusControl : Reflect.get(getAudioService(), "mMediaFocusControl");
            if (controller != null && updateMultiFocus != null) {
                updateMultiFocus.invoke(controller, false);
                multiFocusEnabledByModule = false;
            }
        } catch (Throwable error) {
            log("disableMultiFocus failed: " + error);
        }
    }

    private void startPolling() {
        if (polling) {
            return;
        }
        polling = true;
        handler.postDelayed(poller, POLL_MS);
    }

    private void stopPolling() {
        polling = false;
        handler.removeCallbacks(poller);
    }

    private void evaluateAttenuation() {
        if (!config.enabled() || config.attenuationPercent() <= 0
                || (!config.lowerOnOtherPlayback() && !config.lowerOnOtherRecording())) {
            return;
        }
        Object monitor = getPlaybackMonitor();
        if (monitor == null || playersField == null) {
            return;
        }
        List<Object> players = snapshotPlayers(monitor);
        if (players == null) {
            return;
        }

        Set<Integer> targets;
        synchronized (uidLock) {
            targets = new HashSet<>(targetUids.keySet());
        }
        List<Object> targetPlayers = new ArrayList<>();
        boolean competitor = false;
        for (Object player : players) {
            int uid = intValue(player, "getClientUid", -1);
            int clientPid = intValue(player, "getClientPid", -1);
            int state = intValue(player, "getPlayerState", -1);
            if (state != playerStartedState() || !isProcessAlive(clientPid)) {
                continue;
            }
            if (targets.contains(uid)) {
                targetPlayers.add(player);
                continue;
            }
            if (uid < 10000) {
                continue;
            }
            if (!config.countOtherProtected() && isProtectedUid(uid)) {
                continue;
            }
            if (config.lowerOnOtherPlayback()) {
                Object attributes = call(player, "getAudioAttributes", new Class<?>[0]);
                int usage = intValue(attributes, "getUsage", -1);
                if (usage == AudioAttributes.USAGE_MEDIA
                        || usage == AudioAttributes.USAGE_GAME
                        || usage == AudioAttributes.USAGE_UNKNOWN) {
                    competitor = true;
                }
            }
        }

        boolean otherRecording = config.lowerOnOtherRecording() && hasOtherRecording(targets);
        if (otherRecording) {
            competitor = true;
        }

        long now = SystemClock.uptimeMillis();
        if (competitor) {
            emptySince = 0;
            if (competitorSince == 0) {
                competitorSince = now;
            }
            if (now - competitorSince >= ENTER_DELAY_MS) {
                float scale = 1f - config.attenuationPercent() / 100f;
                applyScale(targetPlayers, scale);
            }
        } else {
            competitorSince = 0;
            if (emptySince == 0) {
                emptySince = now;
            }
            if (now - emptySince >= EXIT_DELAY_MS) {
                restoreAttenuation();
            }
        }
    }

    private void evaluateCompetitorMuting() {
        if (!config.enabled() || config.mode() != ModuleConfig.MODE_EXPERIMENTAL_MUTE) {
            if (appOpsMuteControl.hasMutedUids()) {
                restoreCompetitorMuting();
            }
            return;
        }
        Object monitor = getPlaybackMonitor();
        if (monitor == null || playersField == null) {
            return;
        }
        List<Object> players = snapshotPlayers(monitor);
        if (players == null) {
            return;
        }
        Set<Integer> targets;
        synchronized (uidLock) {
            targets = new HashSet<>(targetUids.keySet());
        }
        boolean protectedPlaying = false;
        List<Object> candidates = new ArrayList<>();
        for (Object player : players) {
            int uid = intValue(player, "getClientUid", -1);
            int clientPid = intValue(player, "getClientPid", -1);
            boolean started = intValue(player, "getPlayerState", -1) == playerStartedState()
                    && isProcessAlive(clientPid);
            if (targets.contains(uid)) {
                protectedPlaying |= started;
                continue;
            }
            if (uid >= 10000 && started) {
                Object attributes = call(player, "getAudioAttributes", new Class<?>[0]);
                if (attributes instanceof AudioAttributes) {
                    AudioAttributes audioAttributes = (AudioAttributes) attributes;
                    if (isMediaUsage(audioAttributes) && !isExemptUsage(audioAttributes)) {
                        candidates.add(player);
                    }
                }
            }
        }
        if (!protectedPlaying) {
            restoreCompetitorMuting();
            return;
        }

        Set<Integer> playingUids = new HashSet<>();
        for (Object player : candidates) {
            int uid = intValue(player, "getClientUid", -1);
            if (uid >= 10000) {
                playingUids.add(uid);
                appOpsMuteControl.mute(uid);
            }
        }
        appOpsMuteControl.restoreExcept(playingUids);
    }

    private void restoreCompetitorMuting() {
        appOpsMuteControl.restoreAll();
    }

    private boolean usesExclusiveFocus() {
        return config.mode() == ModuleConfig.MODE_EXCLUSIVE
                || config.mode() == ModuleConfig.MODE_EXPERIMENTAL_MUTE;
    }

    private boolean hasOtherRecording(Set<Integer> targets) {
        List<?> recordings = queryActiveRecordings();
        if (recordings == null) {
            return false;
        }
        for (Object recording : recordings) {
            int uid = intValue(recording, "getClientUid", -1);
            if (uid < 10000 || targets.contains(uid)) {
                continue;
            }
            if (!config.countOtherProtected() && isProtectedUid(uid)) {
                continue;
            }
            return true;
        }
        return false;
    }

    private List<?> queryActiveRecordings() {
        try {
            if (audioManager == null) {
                audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            }
            if (audioManager != null && !apiRecordingsUnavailable) {
                if (getApiRecordings == null) {
                    getApiRecordings = Reflect.findMethod(
                            audioManager.getClass(), "getActiveRecordingConfigurations", 0);
                    if (getApiRecordings == null) {
                        apiRecordingsUnavailable = true;
                    }
                }
                if (getApiRecordings != null) {
                    Object result = getApiRecordings.invoke(audioManager);
                    if (result instanceof List<?>) {
                        return (List<?>) result;
                    }
                }
            }
        } catch (Throwable error) {
            apiRecordingsUnavailable = true;
            log("AudioManager recording query failed: " + error);
        }
        Object monitor = getRecordMonitor();
        if (monitor == null || getActiveRecordings == null) {
            return null;
        }
        try {
            Object result = getActiveRecordings.invoke(monitor, true);
            return result instanceof List<?> ? (List<?>) result : null;
        } catch (Throwable error) {
            log("Recording query failed: " + error);
            return null;
        }
    }

    private void applyScale(List<Object> players, float scale) {
        boolean scaleChanged = Math.abs(appliedScale - scale) > 0.001f;
        for (Object player : players) {
            int piid = intValue(player, "getPlayerInterfaceId", -1);
            if (piid < 0) {
                continue;
            }
            boolean known;
            synchronized (attenuatedPlayers) {
                known = attenuatedPlayers.contains(piid);
            }
            if (!known || scaleChanged) {
                if (setPlayerVolume(player, scale)) {
                    synchronized (attenuatedPlayers) {
                        attenuatedPlayers.add(piid);
                    }
                    log("Player volume applied: uid=" + intValue(player, "getClientUid", -1)
                            + " piid=" + piid + " scale=" + scale);
                }
            }
        }
        appliedScale = scale;
    }

    private void restoreAttenuation() {
        Object monitor = getPlaybackMonitor();
        List<Object> players = monitor == null ? null : snapshotPlayers(monitor);
        if (players != null) {
            Set<Integer> current = new HashSet<>();
            for (Object player : players) {
                current.add(intValue(player, "getPlayerInterfaceId", -1));
            }
            Set<Integer> toRestore;
            synchronized (attenuatedPlayers) {
                toRestore = new HashSet<>(attenuatedPlayers);
            }
            for (Object player : players) {
                int piid = intValue(player, "getPlayerInterfaceId", -1);
                if (toRestore.contains(piid) && current.contains(piid)) {
                    setPlayerVolume(player, 1f);
                }
            }
        }
        synchronized (attenuatedPlayers) {
            attenuatedPlayers.clear();
        }
        appliedScale = 1f;
        competitorSince = 0;
        emptySince = 0;
    }

    private boolean setPlayerVolume(Object player, float scale) {
        try {
            Object proxy = call(player, "getPlayerProxy", new Class<?>[0]);
            if (proxy == null) {
                log("Player volume skipped: no player proxy, piid="
                        + intValue(player, "getPlayerInterfaceId", -1));
                return false;
            }
            Method setVolume = Reflect.findMethod(proxy.getClass(), "setVolume", 1);
            if (setVolume == null) {
                return false;
            }
            setVolume.invoke(proxy, scale);
            return true;
        } catch (Throwable error) {
            log("Player volume failed: " + error);
            return false;
        }
    }

    private void restoreTargetCallVolume(Object monitor) {
        List<Object> players = snapshotPlayers(monitor);
        if (players == null) {
            return;
        }
        Set<Integer> targets;
        synchronized (uidLock) {
            targets = new HashSet<>(targetUids.keySet());
        }
        for (Object player : players) {
            if (!targets.contains(intValue(player, "getClientUid", -1))) {
                continue;
            }
            setPlayerVolume(player, appliedScale);
        }
    }

    private List<Object> snapshotPlayers(Object monitor) {
        if (monitor == null || playersField == null) {
            return null;
        }
        try {
            Object lock = playerLockField == null ? monitor : playerLockField.get(monitor);
            Map<?, ?> players;
            synchronized (lock) {
                players = new HashMap<>((Map<?, ?>) playersField.get(monitor));
            }
            return new ArrayList<>(players.values());
        } catch (Throwable error) {
            log("Player snapshot failed: " + error);
            return null;
        }
    }

    private boolean hasProtectedPlayback() {
        Object monitor = getPlaybackMonitor();
        if (monitor == null || isPlaybackActiveForUid == null) {
            return false;
        }
        Set<Integer> targets;
        synchronized (uidLock) {
            targets = new HashSet<>(targetUids.keySet());
        }
        for (int uid : targets) {
            try {
                if (Boolean.TRUE.equals(isPlaybackActiveForUid.invoke(monitor, uid))) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private boolean isProtectedUid(int uid) {
        synchronized (uidLock) {
            return targetUids.containsKey(uid);
        }
    }

    private Object getPlaybackMonitor() {
        if (playbackMonitor == null) {
            Object service = getAudioService();
            if (service != null) {
                playbackMonitor = Reflect.get(service, "mPlaybackMonitor");
                if (playbackMonitor != null && isPlaybackActiveForUid == null) {
                    isPlaybackActiveForUid = Reflect.findMethod(
                            playbackMonitor.getClass(), "isPlaybackActiveForUid", 1);
                }
            }
        }
        return playbackMonitor;
    }

    private Object getRecordMonitor() {
        if (recordMonitor == null) {
            Object service = getAudioService();
            if (service != null) {
                recordMonitor = Reflect.get(service, "mRecordMonitor");
                if (recordMonitor != null && getActiveRecordings == null) {
                    getActiveRecordings = Reflect.findMethod(
                            recordMonitor.getClass(), "getActiveRecordingConfigurations", 1);
                }
            }
        }
        return recordMonitor;
    }

    private Object getAudioService() {
        if (audioService != null) {
            return audioService;
        }
        try {
            Class<?> serviceManager = Class.forName("android.os.ServiceManager");
            IBinder binder = (IBinder) serviceManager.getMethod("getService", String.class)
                    .invoke(null, Context.AUDIO_SERVICE);
            Class<?> stub = Class.forName("android.media.IAudioService$Stub");
            audioService = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
        } catch (Throwable error) {
            log("AudioService lookup failed: " + error);
        }
        return audioService;
    }

    private boolean isCallActive() {
        try {
            AudioManager manager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            int mode = manager.getMode();
            return mode == AudioManager.MODE_IN_CALL
                    || mode == AudioManager.MODE_IN_COMMUNICATION
                    || mode == AudioManager.MODE_RINGTONE;
        } catch (Throwable error) {
            return false;
        }
    }

    private boolean isMediaUsage(AudioAttributes attributes) {
        int usage = attributes == null ? AudioAttributes.USAGE_UNKNOWN : attributes.getUsage();
        return usage == AudioAttributes.USAGE_MEDIA
                || usage == AudioAttributes.USAGE_GAME
                || usage == AudioAttributes.USAGE_UNKNOWN;
    }

    private boolean isExemptUsage(AudioAttributes attributes) {
        if (attributes == null) {
            return false;
        }
        int usage = attributes.getUsage();
        return usage == AudioAttributes.USAGE_ALARM
                || usage == USAGE_EMERGENCY
                || usage == USAGE_ACCESSIBILITY
                || usage == AudioAttributes.USAGE_VOICE_COMMUNICATION
                || usage == AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING
                || usage == AudioAttributes.USAGE_NOTIFICATION_RINGTONE
                || usage == AudioAttributes.USAGE_ASSISTANT;
    }

    private static boolean isProcessAlive(int pid) {
        return pid > 0 && new File("/proc/" + pid).exists();
    }

    private int playerStartedState() {
        try {
            Class<?> type = Class.forName("android.media.AudioPlaybackConfiguration");
            Field field = type.getField("PLAYER_STATE_STARTED");
            return field.getInt(null);
        } catch (Throwable error) {
            return 3;
        }
    }

    private static Object call(Object target, String name, Class<?>[] types, Object... args) {
        if (target == null) {
            return null;
        }
        try {
            Method method = Reflect.findMethod(target.getClass(), name, types.length);
            return method == null ? null : method.invoke(target, args);
        } catch (Throwable error) {
            return null;
        }
    }

    private static int intValue(Object target, String name, int fallback) {
        Object value = call(target, name, new Class<?>[0]);
        return value instanceof Integer ? (Integer) value : fallback;
    }

    private void hook(Method method, HookHandler handler) {
        module.hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> handler.handle(chain));
    }

    private void log(String message) {
        Log.i(TAG, message);
        try {
            module.log(Log.INFO, TAG, message);
        } catch (Throwable ignored) {
        }
    }

    private interface HookHandler {
        Object handle(XposedInterface.Chain chain) throws Throwable;
    }
}
