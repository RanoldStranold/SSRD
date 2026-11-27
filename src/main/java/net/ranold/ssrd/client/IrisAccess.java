package net.ranold.ssrd.client;

import java.lang.reflect.Method;

/** Iris public API by reflection. Iris is optional: every answer is false without it. */
public final class IrisAccess {
    private static boolean resolved;
    private static Object api;
    private static Method packInUse;
    private static Method shadowPass;

    private IrisAccess() {
    }

    private static void resolve() {
        resolved = true;
        try {
            Class<?> apiClass = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object instance = apiClass.getMethod("getInstance").invoke(null);
            packInUse = apiClass.getMethod("isShaderPackInUse");
            shadowPass = apiClass.getMethod("isRenderingShadowPass");
            api = instance;
        } catch (Throwable t) {
            api = null;
        }
    }

    public static boolean present() {
        if (!resolved) {
            resolve();
        }
        return api != null;
    }

    public static boolean packInUse() {
        return call(packInUse);
    }

    public static boolean shadowPass() {
        return call(shadowPass);
    }

    private static boolean call(Method method) {
        if (!present()) {
            return false;
        }
        try {
            return (Boolean) method.invoke(api);
        } catch (Throwable t) {
            return false;
        }
    }
}
