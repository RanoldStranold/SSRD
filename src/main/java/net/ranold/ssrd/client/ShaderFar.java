package net.ranold.ssrd.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.ranold.ssrd.Config;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL41;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Shaderpacks drop terrain fragments past their "far" uniform to hand over to LODs.
 * Sub-levels use the same program, so lift "far" while they draw. Iris by reflection: optional.
 */
public final class ShaderFar {
    private static boolean resolved;
    private static Class<?> packShaderClass;

    // per pack program, -1 when it has no "far". new programs after a pack reload
    private static final Map<ShaderInstance, Integer> LOCATIONS = new WeakHashMap<>();

    // true while Sable draws single-block sub-levels. their draw applies the shader again, which
    // re-uploads "far", so VertexBufferFarMixin lifts after that apply
    public static boolean inSingleBlockDraw;

    private ShaderFar() {
    }

    private static void resolve() {
        resolved = true;
        try {
            packShaderClass = Class.forName("net.irisshaders.iris.pipeline.programs.ExtendedShader");
        } catch (Throwable t) {
            packShaderClass = null;
        }
    }

    /** Returns the location to hand to restore(), or -1 when nothing was changed. */
    public static int lift(ShaderInstance shader) {
        if (!resolved) {
            resolve();
        }
        if (packShaderClass == null || shader.getClass() != packShaderClass || IrisAccess.shadowPass()) {
            return -1;
        }

        int location = LOCATIONS.computeIfAbsent(shader, s -> GL20.glGetUniformLocation(s.getId(), "far"));
        float lifted = Config.physicsRenderDistance * 16.0f;
        if (location < 0 || lifted <= vanillaFar()) {
            return -1;
        }
        GL41.glProgramUniform1f(shader.getId(), location, lifted);
        return location;
    }

    public static void restore(ShaderInstance shader, int location) {
        GL41.glProgramUniform1f(shader.getId(), location, vanillaFar());
    }

    // must match Iris CameraUniforms "far"
    static float vanillaFar() {
        return Minecraft.getInstance().options.getEffectiveRenderDistance() * 16;
    }
}
