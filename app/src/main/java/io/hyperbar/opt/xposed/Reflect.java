package io.hyperbar.opt.xposed;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

final class Reflect {
    private static final Set<String> LOGGED = ConcurrentHashMap.newKeySet();
    static void log(String site, Throwable error) {
        if (LOGGED.add(site)) XposedBridge.log("HyperBarOpt " + site + ": " + error);
    }
    static Object field(Object owner, String name) {
        if (owner == null) return null;
        try { return XposedHelpers.getObjectField(owner, name); } catch (Throwable ignored) { return null; }
    }
    static Object staticField(Class<?> owner, String name) {
        if (owner == null) return null;
        try { return XposedHelpers.getStaticObjectField(owner, name); } catch (Throwable ignored) { return null; }
    }
    static Object call(Object owner, String name, Object... args) {
        if (owner == null) return null;
        try { return XposedHelpers.callMethod(owner, name, args); } catch (Throwable ignored) { return null; }
    }
    static Object first(Object... values) {
        for (Object value : values) if (value != null) return value;
        return null;
    }
    static int num(Object value, int fallback) { return value instanceof Number ? ((Number) value).intValue() : fallback; }
    static boolean yes(Object value) { return Boolean.TRUE.equals(value); }
    static Method method(Class<?> owner, String name, Class<?>... types) throws ReflectiveOperationException {
        for (Class<?> type = owner; type != null; type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod(name, types);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) { }
        }
        throw new NoSuchMethodException(owner.getName() + "." + name);
    }
    static Constructor<?> constructor(Class<?> owner, Class<?>... types) throws ReflectiveOperationException {
        Constructor<?> c = owner.getDeclaredConstructor(types);
        c.setAccessible(true);
        return c;
    }
    static Class<?> find(String name, ClassLoader loader) {
        try { return Class.forName(name, false, loader); } catch (Throwable e) { return null; }
    }
}
