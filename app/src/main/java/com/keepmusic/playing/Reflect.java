package com.keepmusic.playing;

import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

public final class Reflect {
    private static final String TAG = "KMP";

    private Reflect() {
    }

    public static Class<?> findClass(String name, ClassLoader loader) {
        try {
            return Class.forName(name, false, loader);
        } catch (Throwable error) {
            log("Class not found: " + name);
            return null;
        }
    }

    public static Method findMethod(Class<?> type, String name, int parameterCount) {
        if (type == null) {
            return null;
        }
        for (Method method : type.getDeclaredMethods()) {
            if (method.getName().equals(name)
                    && method.getParameterCount() == parameterCount) {
                method.setAccessible(true);
                return method;
            }
        }
        log("Method not found: " + type.getName() + "#" + name
                + "/" + parameterCount);
        return null;
    }

    public static Field findField(Class<?> type, String name) {
        Class<?> current = type;
        while (current != null) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        log("Field not found: " + (type == null ? "null" : type.getName()) + "#" + name);
        return null;
    }

    public static Object get(Object target, String fieldName) {
        Field field = findField(target.getClass(), fieldName);
        return field == null ? null : get(field, target);
    }

    public static Object get(Field field, Object target) {
        try {
            return field.get(target);
        } catch (Throwable error) {
            log("Get failed: " + field.getName() + ": " + error);
            return null;
        }
    }

    public static Object call(Object target, String methodName, int parameterCount,
                              Class<?>[] types, Object... arguments) {
        Method method = findMethod(target.getClass(), methodName, parameterCount);
        if (method == null) {
            return null;
        }
        try {
            return method.invoke(target, arguments);
        } catch (Throwable error) {
            log("Call failed: " + target.getClass().getName() + "#" + methodName
                    + ": " + error);
            return null;
        }
    }

    public static Set<Integer> targetUids(HookConfig config, android.content.pm.PackageManager pm) {
        Set<Integer> result = new HashSet<>();
        if (!config.enabled()) {
            return result;
        }
        for (String packageName : config.packages()) {
            try {
                String[] packages = pm.getPackagesForUid(pm.getPackageUid(packageName, 0));
                if (packages != null) {
                    for (String candidate : packages) {
                        if (candidate.equals(packageName)) {
                            result.add(pm.getPackageUid(packageName, 0));
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return result;
    }

    public static void log(String message) {
        Log.i(TAG, message);
    }
}
