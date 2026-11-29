package com.keepmusic.playing;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.IdentityHashMap;
import java.util.Map;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

public final class AppHooks {
    private static final String TAG = "KMP-App";
    private static final int AUDIOFOCUS_GAIN = 3;
    private static final int AUDIOFOCUS_REQUEST_GRANTED = 1;
    private static final long RECOVERY_INTERVAL_MS = 2000;
    private static final long PAUSE_GRACE_MS = 3000;

    private final XposedModule module;
    private final Context context;
    private final String packageName;
    private final int uid;
    private final HookConfig config;
    private final SharedPreferences preferences;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<Object, Object> wrappersByOriginal = new IdentityHashMap<>();
    private final Map<Object, Object> wrappersByBuilder = new IdentityHashMap<>();
    private final Map<AudioFocusRequest, AudioFocusRequest> upgradedRequests =
            new IdentityHashMap<>();
    private final AudioManager audioManager;

    private volatile boolean desiredPlaying;
    private volatile boolean recovering;
    private volatile long lastFocusLossAt;
    private volatile long lastPlayingAt;
    private volatile long lastRecoveryAt;
    private volatile int recoveryCount;
    private volatile MediaSession lastSession;
    private volatile AudioFocusRequest recoveryRequest;

    private final AudioManager.OnAudioFocusChangeListener recoveryListener = focus -> {
        if (focus == AUDIOFOCUS_GAIN) {
            recoveryCount = 0;
        }
    };

    private final SharedPreferences.OnSharedPreferenceChangeListener preferenceListener =
            (changed, key) -> handler.post(this::onConfigChanged);

    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            try {
                config.refresh(module);
                maybeRecover();
            } catch (Throwable error) {
                log("Watchdog error: " + error);
            }
            handler.postDelayed(this, RECOVERY_INTERVAL_MS);
        }
    };

    private AppHooks(XposedModule module, Context context, String packageName,
                     SharedPreferences preferences) {
        this.module = module;
        this.context = context;
        this.packageName = packageName;
        this.uid = Process.myUid();
        this.config = HookConfig.from(preferences);
        this.preferences = preferences;
        this.audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
    }

    public static void install(XposedModule module, ClassLoader loader, Context context,
                               String packageName, SharedPreferences preferences) {
        AppHooks hooks = new AppHooks(module, context, packageName, preferences);
        hooks.installInternal(loader);
    }

    private void installInternal(ClassLoader loader) {
        Class<?> audioManagerType = Reflect.findClass("android.media.AudioManager", loader);
        if (audioManagerType != null) {
            for (Method method : audioManagerType.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                if (method.getName().equals("requestAudioFocus")) {
                    hook(method, this::onRequestFocus);
                } else if (method.getName().equals("abandonAudioFocus")) {
                    hook(method, this::onAbandonFocus);
                }
            }
        }

        Class<?> focusRequestBuilder = Reflect.findClass(
                "android.media.AudioFocusRequest$Builder", loader);
        if (focusRequestBuilder != null) {
            for (Method method : focusRequestBuilder.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                if (method.getName().equals("setOnAudioFocusChangeListener")) {
                    hook(method, this::onSetFocusListener);
                } else if (method.getName().equals("build")) {
                    hook(method, this::onBuildFocusRequest);
                }
            }
        }

        Class<?> mediaSession = Reflect.findClass("android.media.session.MediaSession", loader);
        Method setPlaybackState = Reflect.findMethod(mediaSession, "setPlaybackState", 1);        if (setPlaybackState != null) {
            module.hook(setPlaybackState)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        onPlaybackState((PlaybackState) chain.getArg(0),
                                (MediaSession) chain.getThisObject());
                        return result;
                    });
        }

        recoveryRequest = new AudioFocusRequest.Builder(AUDIOFOCUS_GAIN)
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                .setWillPauseWhenDucked(false)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener(recoveryListener, handler)
                .build();

        preferences.registerOnSharedPreferenceChangeListener(preferenceListener);
        handler.postDelayed(watchdog, RECOVERY_INTERVAL_MS);
        log("Installed app hooks for " + packageName);
    }

    private Object onRequestFocus(XposedInterface.Chain chain) throws Throwable {
        if (recovering || !config.protects(packageName)) {
            return chain.proceed();
        }
        Object[] args = chain.getArgs().toArray();
        boolean changed = false;
        for (int index = 0; index < args.length; index++) {
            Object argument = args[index];
            if (argument instanceof AudioFocusRequest) {
                AudioFocusRequest original = (AudioFocusRequest) argument;
                AudioFocusRequest upgraded = upgradeRequest(original);
                if (upgraded != original) {
                    args[index] = upgraded;
                    changed = true;
                }
            } else if (argument instanceof AudioManager.OnAudioFocusChangeListener) {
                args[index] = wrapListener(argument);
                changed = true;
            }
        }
        if (args.length > 1 && args[1] instanceof Integer) {
            int hint = (Integer) args[1];
            if (hint != AUDIOFOCUS_GAIN) {
                args[1] = AUDIOFOCUS_GAIN;
                changed = true;
            }
        }
        return changed ? chain.proceed(args) : chain.proceed();
    }

    private Object onAbandonFocus(XposedInterface.Chain chain) throws Throwable {
        if (!config.protects(packageName)) {
            return chain.proceed();
        }
        if (desiredPlaying) {
            return AUDIOFOCUS_REQUEST_GRANTED;
        }
        Object[] args = chain.getArgs().toArray();
        boolean changed = false;
        for (int index = 0; index < args.length; index++) {
            Object replacement = upgradedRequests.get(args[index]);
            if (replacement == null) {
                replacement = wrappersByOriginal.get(args[index]);
            }
            if (replacement != null) {
                args[index] = replacement;
                changed = true;
            }
        }
        return changed ? chain.proceed(args) : chain.proceed();
    }

    private Object onSetFocusListener(XposedInterface.Chain chain) throws Throwable {
        Object original = chain.getArg(0);
        if (original == null) {
            return chain.proceed();
        }
        Object wrapper = wrapListener(original);
        wrappersByBuilder.put(chain.getThisObject(), wrapper);
        Object[] args = chain.getArgs().toArray();
        args[0] = wrapper;
        return chain.proceed(args);
    }

    private Object onBuildFocusRequest(XposedInterface.Chain chain) throws Throwable {
        Object result = chain.proceed();
        Object wrapper = wrappersByBuilder.remove(chain.getThisObject());
        if (result != null && wrapper != null) {
            wrappersByOriginal.put(result, wrapper);
        }
        return result;
    }

    private AudioFocusRequest upgradeRequest(AudioFocusRequest original) {
        synchronized (upgradedRequests) {
            AudioFocusRequest existing = upgradedRequests.get(original);
            if (existing != null) {
                return existing;
            }
        }
        try {
            AudioFocusRequest.Builder builder = new AudioFocusRequest.Builder(original);
            if (original.getFocusGain() != AUDIOFOCUS_GAIN) {
                builder.setFocusGain(AUDIOFOCUS_GAIN);
            }
            builder.setWillPauseWhenDucked(false);
            builder.setAcceptsDelayedFocusGain(false);
            Object wrapper = wrappersByOriginal.get(original);
            if (wrapper instanceof AudioManager.OnAudioFocusChangeListener) {
                builder.setOnAudioFocusChangeListener(
                        (AudioManager.OnAudioFocusChangeListener) wrapper, handler);
            }
            AudioFocusRequest upgraded = builder.build();
            synchronized (upgradedRequests) {
                upgradedRequests.put(original, upgraded);
            }
            return upgraded;
        } catch (Throwable error) {
            log("Unable to upgrade focus request: " + error);
            return original;
        }
    }

    private Object wrapListener(Object original) {
        synchronized (wrappersByOriginal) {
            Object existing = wrappersByOriginal.get(original);
            if (existing != null) {
                return existing;
            }
            ClassLoader loader = original.getClass().getClassLoader();
            if (loader == null) {
                loader = AudioManager.OnAudioFocusChangeListener.class.getClassLoader();
            }
            Object wrapper = Proxy.newProxyInstance(loader,
                    new Class<?>[]{AudioManager.OnAudioFocusChangeListener.class},
                    (proxy, method, arguments) -> {
                        if (method.getName().equals("onAudioFocusChange")
                                && arguments != null && arguments.length > 0
                                && arguments[0] instanceof Integer) {
                            int focus = (Integer) arguments[0];
                            if (focus < 0) {
                                lastFocusLossAt = SystemClock.uptimeMillis();
                                if (shouldIgnoreLoss()) {
                                    return null;
                                }
                            } else if (focus == AUDIOFOCUS_GAIN) {
                                recoveryCount = 0;
                            }
                        }
                        try {
                            return method.invoke(original, arguments);
                        } catch (InvocationTargetException error) {
                            throw error.getCause();
                        }
                    });
            wrappersByOriginal.put(original, wrapper);
            wrappersByOriginal.put(wrapper, wrapper);
            return wrapper;
        }
    }

    private boolean shouldIgnoreLoss() {
        if (!desiredPlaying) {
            return false;
        }
        if (config.callPolicy() == ModuleConfig.CALLS_EXPERIMENTAL) {
            return true;
        }
        boolean callActive = isCallActive();
        if (config.callPolicy() == ModuleConfig.CALLS_FIRST && callActive) {
            return false;
        }
        if (config.callPolicy() == ModuleConfig.CALLS_VOIP_ENHANCED && callActive) {
            return true;
        }
        return true;
    }

    private void onPlaybackState(PlaybackState state, MediaSession session) {
        if (state == null) {
            desiredPlaying = false;
            releaseRecoveryFocus();
            return;
        }
        switch (state.getState()) {
            case PlaybackState.STATE_PLAYING:
                desiredPlaying = true;
                lastSession = session;
                lastPlayingAt = SystemClock.uptimeMillis();
                recoveryCount = 0;
                break;
            case PlaybackState.STATE_PAUSED:
            case PlaybackState.STATE_STOPPED:
            case PlaybackState.STATE_NONE:
                long now = SystemClock.uptimeMillis();
                boolean recentFocusLoss = lastFocusLossAt > 0
                        && now - lastFocusLossAt <= PAUSE_GRACE_MS;
                if (!recentFocusLoss) {
                    desiredPlaying = false;
                    releaseRecoveryFocus();
                }
                break;
            default:
                if (session != null) {
                    lastSession = session;
                }
                break;
        }
    }

    private void maybeRecover() {
        if (!desiredPlaying || !config.protects(packageName)) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - lastPlayingAt < 1200 || now - lastRecoveryAt < RECOVERY_INTERVAL_MS) {
            return;
        }
        if (recoveryCount >= 3) {
            if (now - lastRecoveryAt < 10000) {
                return;
            }
            recoveryCount = 0;
        }
        MediaSession session = lastSession;
        if (session == null) {
            return;
        }
        recovering = true;
        try {
            int result = audioManager.requestAudioFocus(recoveryRequest);
            if (result != AUDIOFOCUS_REQUEST_GRANTED) {
                log("Recovery focus request returned " + result);
            }
            long eventTime = SystemClock.uptimeMillis();
            dispatchPlay(session, new KeyEvent(eventTime, eventTime,
                    KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 0));
            dispatchPlay(session, new KeyEvent(eventTime, eventTime,
                    KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY, 0));
            lastRecoveryAt = now;
            recoveryCount++;
        } catch (Throwable error) {
            log("Recovery failed: " + error);
        } finally {
            recovering = false;
        }
    }

    private void releaseRecoveryFocus() {
        try {
            if (recoveryRequest != null) {
                Method method = AudioManager.class.getDeclaredMethod(
                        "abandonAudioFocus", AudioFocusRequest.class);
                method.setAccessible(true);
                method.invoke(audioManager, recoveryRequest);
            }
        } catch (Throwable error) {
            log("Release recovery focus failed: " + error);
        }
    }

    private void dispatchPlay(MediaSession session, KeyEvent event) throws Throwable {
        Method method = MediaSession.class.getDeclaredMethod(
                "dispatchMediaKeyEvent", KeyEvent.class);
        method.setAccessible(true);
        method.invoke(session, event);
    }

    private void onConfigChanged() {
        if (!config.protects(packageName)) {
            desiredPlaying = false;
            releaseRecoveryFocus();
        }
    }

    private boolean isCallActive() {
        try {
            int mode = audioManager.getMode();
            return mode == AudioManager.MODE_IN_CALL
                    || mode == AudioManager.MODE_IN_COMMUNICATION
                    || mode == AudioManager.MODE_RINGTONE;
        } catch (Throwable error) {
            return false;
        }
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

    public static Context currentContext(String packageName) {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Object thread = activityThread.getMethod("currentActivityThread").invoke(null);
            Object application = activityThread.getMethod("getApplication").invoke(thread);
            if (application instanceof Context) {
                return (Context) application;
            }
            Context systemContext = (Context) activityThread.getMethod("getSystemContext")
                    .invoke(thread);
            if (packageName == null) {
                return systemContext;
            }
            return systemContext.createPackageContext(packageName, 0);
        } catch (Throwable error) {
            return null;
        }
    }

    private interface HookHandler {
        Object handle(XposedInterface.Chain chain) throws Throwable;
    }
}
