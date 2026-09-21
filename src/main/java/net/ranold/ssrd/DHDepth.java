package net.ranold.ssrd;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

public final class DHDepth {

    public static final String FORWARD_Z = "FORWARD_Z";
    public static final String REVERSE_Z = "REVERSE_Z";
    public static final String NEG_ONE_TO_POS_ONE = "NEG_ONE_TO_POS_ONE";

    private static boolean resolved = false;

    private static Field renderProxyField = null;
    private static Method apiDepthDirectionMethod = null;
    private static Method apiDepthRangeMethod = null;

    private static Object singletonInjector = null;
    private static Method singletonGetMethod = null;
    private static Class<?> renderDefinitionClass = null;
    private static Method renderDepthMethod = null;
    private static Method internalDepthRangeMethod = null;

    private DHDepth() {
    }

    private static synchronized void resolve() {
        if (resolved) {
            return;
        }
        resolved = true;

        try {
            Class<?> delayed = Class.forName("com.seibel.distanthorizons.api.DhApi$Delayed");
            renderProxyField = delayed.getField("renderProxy");

            Class<?> proxyClass = Class.forName("com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderProxy");
            apiDepthDirectionMethod = findMethod(proxyClass, "getDepthDirection");
            apiDepthRangeMethod = findMethod(proxyClass, "getDepthRange");
        } catch (Throwable ignored) {
            renderProxyField = null;
            apiDepthDirectionMethod = null;
            apiDepthRangeMethod = null;
        }

        try {
            Class<?> injectorClass = Class.forName("com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector");
            singletonInjector = injectorClass.getField("INSTANCE").get(null);
            singletonGetMethod = injectorClass.getMethod("get", Class.class);

            renderDefinitionClass = Class.forName("com.seibel.distanthorizons.core.wrapperInterfaces.render.AbstractDhRenderApiDefinition");
            renderDepthMethod = findMethod(renderDefinitionClass, "getRenderDepth");
            internalDepthRangeMethod = findMethod(renderDefinitionClass, "getDepthRange");
        } catch (Throwable ignored) {
            singletonInjector = null;
            singletonGetMethod = null;
            renderDefinitionClass = null;
            renderDepthMethod = null;
            internalDepthRangeMethod = null;
        }
    }

    private static Method findMethod(Class<?> owner, String name) {
        try {
            return owner.getMethod(name);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    public static String depthDirection() {
        resolve();
        String fromApi = invokeEnum(renderProxy(), apiDepthDirectionMethod);
        return fromApi != null ? fromApi : invokeEnum(renderDefinition(), renderDepthMethod);
    }

    public static String depthRange() {
        resolve();
        String fromApi = invokeEnum(renderProxy(), apiDepthRangeMethod);
        return fromApi != null ? fromApi : invokeEnum(renderDefinition(), internalDepthRangeMethod);
    }

    public static String describe() {
        resolve();
        return "apiDirection=" + invokeEnum(renderProxy(), apiDepthDirectionMethod)
                + " apiRange=" + invokeEnum(renderProxy(), apiDepthRangeMethod)
                + " internalRenderDepth=" + invokeEnum(renderDefinition(), renderDepthMethod)
                + " internalRange=" + invokeEnum(renderDefinition(), internalDepthRangeMethod);
    }

    private static Object renderProxy() {
        if (renderProxyField == null) {
            return null;
        }
        try {
            return renderProxyField.get(null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object renderDefinition() {
        if (singletonInjector == null || singletonGetMethod == null || renderDefinitionClass == null) {
            return null;
        }
        try {
            return singletonGetMethod.invoke(singletonInjector, renderDefinitionClass);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String invokeEnum(Object target, Method method) {
        if (target == null || method == null) {
            return null;
        }
        try {
            Object value = method.invoke(target);
            return value instanceof Enum<?> constant ? constant.name() : null;
        } catch (Throwable t) {
            return null;
        }
    }
}
