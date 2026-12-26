package net.ranold.ssrd.client;

import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

/**
 * Flywheel draws (bearings, propellers, steam engines) of far sub-levels into the private depth (SubLevelDepth). The
 * mixins sort those draws last and wrap them in one swap per pass; this class says which draws are far and moves the
 * near plane in Flywheel's frame uniforms. Flywheel backend classes are reached by reflection (only its API is on the
 * compile classpath). Any doubt means "not far", which leaves Flywheel exactly as it was. Render thread only.
 */
public final class FarFlywheel {
    public static boolean enabled = !"false".equals(System.getProperty("ssrd.farFlywheel"));
    public static int swaps;

    // far Sable lighting scene ids this frame; generation changes whenever that set changes (draws must be sorted again)
    private static int[] farScenes = new int[0];
    private static int generation;
    private static boolean frameReady;
    // a far sub-level is on screen this frame; the sort order ignores this, so panning never sorts again
    private static boolean farOnScreen;
    private static final Map<Object, Boolean> ENV_FAR = new IdentityHashMap<>();

    private static boolean broken;
    private static Field sceneIdField, groupKeyField, indirectInstancerField, instancerEnvField, frameBufferField, viewProjField;
    private static Method groupKeyEnv, multiDrawStart, bufferPtr, bufferDirty, bufferBind;
    private static int vpOffset = -1, bufferSize;

    private static boolean open;
    private static final Matrix4f VP = new Matrix4f();
    private static final Matrix4f VP_PRIVATE = new Matrix4f();

    private FarFlywheel() {}

    public static void newFrame() {
        frameReady = false;
        ENV_FAR.clear();
    }

    private static boolean active() {
        return enabled && !broken && SubLevelDepth.usable() && !IrisAccess.packInUse();
    }

    /** Changes whenever the set of far sub-levels changes; the draw managers sort again then. */
    public static int generation() {
        ensureFrame();
        return generation;
    }

    private static void ensureFrame() {
        if (frameReady) {
            return;
        }
        frameReady = true;
        farOnScreen = false;
        int[] scenes = new int[0];
        Minecraft mc = Minecraft.getInstance();
        if (active() && mc.level != null) {
            SubLevelContainer container = SubLevelContainer.getContainer(mc.level);
            if (container != null) {
                Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
                int n = 0;
                for (Object o : container.getAllSubLevels()) {
                    if (!(o instanceof ClientSubLevel subLevel) || subLevel.getLightingSceneId() < 1) {
                        continue;
                    }
                    BoundingBox3dc box = subLevel.boundingBox();
                    if (SubLevelDepth.isFar(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ(), cam.x, cam.y, cam.z)) {
                        if (n == scenes.length) {
                            scenes = Arrays.copyOf(scenes, Math.max(8, n * 2));
                        }
                        scenes[n++] = subLevel.getLightingSceneId();
                        farOnScreen = farOnScreen || ShipView.onScreen(box, ShipView.PARTS);
                    }
                }
                scenes = Arrays.copyOf(scenes, n);
                Arrays.sort(scenes);
            }
        }
        if (!Arrays.equals(scenes, farScenes)) {
            farScenes = scenes;
            generation++;
        }
    }

    /** environment: a Flywheel Environment; far when it is a Sable sub-level embedding of a far sub-level. */
    public static boolean farEnvironment(Object environment) {
        if (environment == null || !active()) {
            return false;
        }
        ensureFrame();
        if (farScenes.length == 0) {
            return false;
        }
        Boolean far = ENV_FAR.get(environment);
        if (far == null) {
            far = false;
            try {
                if (sceneIdField == null || !sceneIdField.getDeclaringClass().isInstance(environment)) {
                    sceneIdField = find(environment.getClass(), "sable$sceneId");
                }
                if (sceneIdField != null) {
                    far = Arrays.binarySearch(farScenes, sceneIdField.getInt(environment)) >= 0;
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                fail(e);
            }
            ENV_FAR.put(environment, far);
        }
        return far;
    }

    /** Instancing backend InstancedDraw. */
    public static boolean farInstancedDraw(Object draw) {
        if (!active()) {
            return false;
        }
        try {
            if (groupKeyField == null) {
                groupKeyField = draw.getClass().getField("groupKey");
            }
            Object key = groupKeyField.get(draw);
            if (groupKeyEnv == null) {
                groupKeyEnv = key.getClass().getMethod("environment");
            }
            return farEnvironment(groupKeyEnv.invoke(key));
        } catch (ReflectiveOperationException | RuntimeException e) {
            fail(e);
            return false;
        }
    }

    /** Indirect backend IndirectDraw. */
    public static boolean farIndirectDraw(Object draw) {
        if (!active()) {
            return false;
        }
        try {
            if (indirectInstancerField == null) {
                indirectInstancerField = find(draw.getClass(), "instancer");
            }
            Object instancer = indirectInstancerField.get(draw);
            if (instancerEnvField == null) {
                instancerEnvField = instancer.getClass().getField("environment");
            }
            return farEnvironment(instancerEnvField.get(instancer));
        } catch (ReflectiveOperationException | RuntimeException e) {
            fail(e);
            return false;
        }
    }

    /** IndirectCullingGroup.MultiDraw: far when its first draw is (sorting and splitting keep a MultiDraw all far or all near). */
    public static boolean farMultiDraw(Object multiDraw, java.util.List<?> indirectDraws) {
        if (!active()) {
            return false;
        }
        try {
            if (multiDrawStart == null) {
                multiDrawStart = multiDraw.getClass().getDeclaredMethod("start");
                multiDrawStart.setAccessible(true);
            }
            int start = (int) multiDrawStart.invoke(multiDraw);
            return start >= 0 && start < indirectDraws.size() && farIndirectDraw(indirectDraws.get(start));
        } catch (ReflectiveOperationException | RuntimeException e) {
            fail(e);
            return false;
        }
    }

    /** Before the first far draw of a pass: private depth on, Flywheel's view-projection moved to the private near. */
    public static void openPass() {
        if (open || !active() || !farOnScreen) {
            return;
        }
        if (!SubLevelDepth.openScreen()) {
            return;
        }
        if (!writeViewProjection(true)) {
            SubLevelDepth.closeScreen();
            return;
        }
        open = true;
        swaps++;
    }

    /** End of a pass: uniforms and Minecraft depth back. */
    public static void closePass() {
        if (!open) {
            return;
        }
        open = false;
        writeViewProjection(false);
        SubLevelDepth.closeScreen();
    }

    // FrameUniforms.BUFFER holds flw_viewProjection (gl_Position = flw_viewProjection * pos); found by its value, so no
    // layout offsets are hard-coded
    private static boolean writeViewProjection(boolean toPrivate) {
        try {
            if (frameBufferField == null) {
                Class<?> frame = Class.forName("dev.engine_room.flywheel.backend.engine.uniform.FrameUniforms");
                frameBufferField = find(frame, "BUFFER");
                viewProjField = find(frame, "VIEW_PROJECTION");
                Class<?> buffer = frameBufferField.getType();
                bufferPtr = buffer.getMethod("ptr");
                bufferDirty = buffer.getMethod("markDirty");
                bufferBind = buffer.getMethod("bind");
                Field size = find(frame, "SIZE");
                bufferSize = size == null ? 0 : size.getInt(null);
            }
            Object buffer = frameBufferField.get(null);
            long ptr = (long) bufferPtr.invoke(buffer);
            VP.set((Matrix4f) viewProjField.get(null));
            if (toPrivate) {
                if (vpOffset < 0 || !matches(ptr + vpOffset, VP)) {
                    vpOffset = locate(ptr, VP);
                    if (vpOffset < 0) {
                        return false;
                    }
                }
                SubLevelDepth.toPrivate(VP, VP_PRIVATE).getToAddress(ptr + vpOffset);
            } else {
                VP.getToAddress(ptr + vpOffset);
            }
            bufferDirty.invoke(buffer);
            bufferBind.invoke(buffer);
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            fail(e);
            return false;
        }
    }

    // the matrix is written column-major on 4-byte steps; never read past the block (SIZE)
    private static int locate(long ptr, Matrix4f m) {
        for (int off = 0; off <= bufferSize - 64; off += 4) {
            if (matches(ptr + off, m)) {
                return off;
            }
        }
        return -1;
    }

    private static boolean matches(long address, Matrix4f m) {
        float[] f = m.get(new float[16]);
        for (int i = 0; i < 16; i++) {
            if (MemoryUtil.memGetFloat(address + 4L * i) != f[i]) {
                return false;
            }
        }
        return true;
    }

    private static Field find(Class<?> type, String name) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static void fail(Throwable e) {
        if (!broken) {
            broken = true;
            com.mojang.logging.LogUtils.getLogger().warn("SSRD: far Flywheel depth fix turned off: {}", e.toString());
        }
    }
}
