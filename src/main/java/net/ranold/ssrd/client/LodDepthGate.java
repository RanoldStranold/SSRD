package net.ranold.ssrd.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import net.ranold.ssrd.DHDepth;
import net.ranold.ssrd.SSRDState;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL43;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;

/**
 * DH keeps LOD depth in its own texture, so nothing depth-tests a far sub-level against nearer LOD
 * terrain: shaderpacks let Minecraft's depth always win, and without shaders only DH's fade pass
 * hides it. While the gate is open, LOD depth sits in Minecraft's depth texture so normal depth
 * testing hides those fragments; closing puts the old depth back wherever nothing new was drawn, so
 * the shaderpack and DH still see LOD pixels as empty.
 */
public final class LodDepthGate {
    // off switch: -Dssrd.lodDepthGate=false. the feature check flips it too
    public static volatile boolean enabled = !"false".equals(System.getProperty("ssrd.lodDepthGate"));
    // DH's vanilla fade blends every Minecraft pixel past its fade distance into DH's color, which is sky where no
    // LOD is drawn: far sub-levels against open sky vanished (user report 2026-11-27). The shield hides them from
    // the fade. off switch: -Dssrd.fadeShield=false
    public static volatile boolean shieldEnabled = !"false".equals(System.getProperty("ssrd.fadeShield"));
    // gates opened since start, read by the feature check
    public static int opened;
    // fade passes where the shield ran, read by the feature check
    public static int shieldRuns;
    // layers the sub-level mask was drawn for, read by the feature check
    public static int maskRuns;

    private static final int FIRST_UNIT = 0;
    private static final int SECOND_UNIT = 1;
    // ~3 steps of a 24 bit depth buffer: keeps a sub-level resting on LOD ground from z-fighting it
    private static final float DEPTH_BIAS = 2.0e-7f;

    private static final String VERTEX = """
            #version 330 core
            void main() {
                vec2 corner = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
            }
            """;

    // mode 0: LOD depth as Minecraft depth. mode 1: saved depth where the mask is set.
    // mode 2: "nothing drawn" on sub-level pixels (or past vanilla range) with no LOD in front of them.
    // mode 3: marks pixels whose depth changed while Sable drew (the sub-level mask)
    private static final String FRAGMENT = """
            #version 330 core
            uniform sampler2D uFirst;
            uniform sampler2D uSaved;
            uniform int uMode;
            uniform float uLodM22;
            uniform float uLodM32;
            uniform float uMcNear;
            uniform float uMinDist;
            uniform float uBias;
            uniform vec2 uInvProj;
            uniform vec2 uViewport;
            uniform mat3 uViewToWorld;
            uniform sampler2D uMask;
            uniform int uUseMask;
            out vec4 fragColor;
            void main() {
                ivec2 pixel = ivec2(gl_FragCoord.xy);
                if (uMode == 0) {
                    float lod = texelFetch(uFirst, pixel, 0).r;
                    if (lod <= 0.0 || lod >= 1.0) discard;
                    float ndcZ = lod * 2.0 - 1.0;
                    // perspective depth row (m22, m32), forward or reverse Z
                    float viewDepth = uLodM32 / (ndcZ + uLodM22);
                    if (viewDepth <= 0.0) discard;
                    vec2 ndc = gl_FragCoord.xy / uViewport * 2.0 - 1.0;
                    if (viewDepth * length(vec3(ndc * uInvProj, 1.0)) < uMinDist) discard;
                    float depth = 1.0 - uMcNear / viewDepth + uBias;
                    if (depth >= 1.0) discard;
                    gl_FragDepth = depth;
                    fragColor = vec4(1.0);
                } else if (uMode == 2) {
                    float mc = texelFetch(uSaved, pixel, 0).r;
                    if (mc >= 1.0) discard;
                    float dist = uMcNear / (1.0 - mc);
                    vec2 ndc = gl_FragCoord.xy / uViewport * 2.0 - 1.0;
                    vec3 world = uViewToWorld * vec3(ndc * uInvProj * dist, -dist);
                    // a sub-level drew here (any distance), or vanilla terrain cannot reach this far
                    bool subLevel = uUseMask == 1 && texelFetch(uMask, pixel, 0).r > 0.5;
                    if (!subLevel && length(world.xz) < uMinDist) discard;
                    float lod = texelFetch(uFirst, pixel, 0).r;
                    if (lod > 0.0 && lod < 1.0) {
                        float lodView = uLodM32 / ((lod * 2.0 - 1.0) + uLodM22);
                        // LOD at or in front of this fragment (the open gate's own depth): DH fades it as usual
                        if (lodView > 0.0 && lodView < dist * 1.01) discard;
                    }
                    gl_FragDepth = 1.0;
                    fragColor = vec4(0.0);
                } else if (uMode == 3) {
                    // sub-level mask: depth changed while Sable drew
                    if (texelFetch(uFirst, pixel, 0).r == texelFetch(uSaved, pixel, 0).r) discard;
                    fragColor = vec4(1.0);
                } else {
                    if (texelFetch(uFirst, pixel, 0).r < 0.5) discard;
                    gl_FragDepth = texelFetch(uSaved, pixel, 0).r;
                    fragColor = vec4(0.0);
                }
            }
            """;

    private static boolean open;
    private static boolean farChecked;
    private static boolean anyFar;
    private static boolean supportChecked;
    private static boolean supported;
    private static boolean failed;
    // this frame: Iris pack in use
    private static boolean shaderPack;

    private static int program;
    private static int vao;
    private static int depthFbo;
    private static int maskFbo;
    private static int savedTex;
    private static int maskTex;
    private static int shieldTex;
    private static boolean shielded;
    // sub-level mask: DH's fade start moves with its dynamic overdraw, often inside vanilla range, so far
    // sub-levels in that band need marking by pixel, not by distance (user report 2026-11-27, vrd 12, 150 blocks)
    private static int subBeforeTex;
    private static int subMaskTex;
    private static int subMaskFbo;
    private static boolean maskActive;
    private static boolean maskClearedThisFrame;
    private static boolean maskWantedChecked;
    private static boolean maskWanted;
    private static java.lang.reflect.Field fadeField;
    private static java.lang.reflect.Method fadeGet;
    private static boolean fadeLookupFailed;
    private static final int MASK_UNIT = 2;
    private static int uMode, uLodM22, uLodM32, uMcNear, uMinDist, uBias, uInvProj, uViewport, uViewToWorld, uMask, uUseMask;

    // what the textures and framebuffers were built for
    private static int builtDepthTex;
    private static int builtWidth;
    private static int builtHeight;
    private static int builtFormat;
    // Minecraft's depth texture attached again since the last frameStart
    private static boolean attachedThisFrame;
    private static int checkedLodTex;

    // inputs of the open gate. closing repeats the seed pass and must produce the same depth values
    private static int lodTex;
    private static float lodM22, lodM32, mcNear, minDist, invProjX, invProjY;

    private static final State STATE = new State();

    private LodDepthGate() {
    }

    /** Start of each level render. */
    public static void frameStart() {
        // a gate still open here was never closed; its depth is gone with the cleared frame
        open = false;
        farChecked = false;
        maskActive = false;
        maskClearedThisFrame = false;
        maskWantedChecked = false;
        attachedThisFrame = false;
        SSRDState.DH_DEPTH_VALID = false;
        if (supported) {
            DhLodDepth.fresh = false;
        }
    }

    public static boolean isOpen() {
        return open;
    }

    /** Opens the gate if there is anything to sort. No-op when already open. */
    public static void begin() {
        if (open || !enabled || failed || !usable()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        RenderTarget main = mc.getMainRenderTarget();
        Matrix4f projection = SSRDState.PURE_PROJ_MATRIX;
        int mcDepth = main.getDepthTextureId();
        int lod = DhLodDepth.depthTexture();
        // forward-Z perspective only
        if (mcDepth <= 0 || lod <= 0 || projection == null || Math.abs(projection.m22() + 1.0f) > 0.1f) {
            return;
        }

        STATE.capture();
        try {
            if (!build(mcDepth, lod, main.width, main.height)) {
                return;
            }
            lodTex = lod;
            if (shaderPack) {
                // Iris: perspective(fov, aspect, near, far), forward Z
                float near = DhLodDepth.near;
                float far = DhLodDepth.far;
                lodM22 = -(far + near) / (far - near);
                lodM32 = -2.0f * far * near / (far - near);
            } else {
                lodM22 = SSRDState.DH_DEPTH_M22;
                lodM32 = SSRDState.DH_DEPTH_M32;
            }
            // same near as the sub-level projection in VanillaDispatcherMixin
            mcNear = projection.m32() / (projection.m22() - 1.0f);
            minDist = ShaderFar.vanillaFar();
            invProjX = 1.0f / projection.m00();
            invProjY = 1.0f / projection.m11();

            GL43.glCopyImageSubData(mcDepth, GL11.GL_TEXTURE_2D, 0, 0, 0, 0,
                    savedTex, GL11.GL_TEXTURE_2D, 0, 0, 0, 0, builtWidth, builtHeight, 1);

            preparePass(depthFbo);
            GL11.glColorMask(false, false, false, false);
            GL11.glDepthMask(true);
            GL11.glDepthFunc(GL11.GL_LESS);
            drawLodDepth();

            open = true;
            opened++;
        } finally {
            STATE.restore();
        }
    }

    /** Closes the gate. No-op when not open. */
    public static void end() {
        if (!open) {
            return;
        }
        open = false;
        STATE.capture();
        try {
            // mark pixels that still hold the LOD depth: nothing was drawn in front of it
            preparePass(maskFbo);
            GL11.glColorMask(true, true, true, true);
            GL30.glClearBufferfv(GL11.GL_COLOR, 0, new float[] {0.0f, 0.0f, 0.0f, 0.0f});
            GL11.glDepthMask(false);
            GL11.glDepthFunc(GL11.GL_EQUAL);
            drawLodDepth();

            // those pixels get their old depth back
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, depthFbo);
            GL11.glColorMask(false, false, false, false);
            GL11.glDepthMask(true);
            GL11.glDepthFunc(GL11.GL_ALWAYS);
            bind(FIRST_UNIT, maskTex);
            bind(SECOND_UNIT, savedTex);
            GL20.glUniform1i(uMode, 1);
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
        } finally {
            STATE.restore();
        }
    }

    /** Before DH's vanilla fade: far sub-level pixels read as empty, so the fade leaves them alone. */
    public static void shieldBegin() {
        shielded = false;
        if (!shieldEnabled || failed || !supportChecked || !supported || IrisAccess.packInUse()) {
            return;
        }
        // a sub-level drawn this frame (the mask) or one past vanilla range: nearer sub-levels sit in DH's fade
        // band too, wherever its moving fade start is (user, vrd 12, while moving: 150 to 165 blocks)
        if (!DhLodDepth.fresh || !SSRDState.DH_DEPTH_VALID || !DHDepth.NEG_ONE_TO_POS_ONE.equals(DHDepth.depthRange())
                || !(maskClearedThisFrame || anyFarSubLevel())) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        RenderTarget main = mc.getMainRenderTarget();
        Matrix4f projection = SSRDState.PURE_PROJ_MATRIX;
        int mcDepth = main.getDepthTextureId();
        int lod = DhLodDepth.depthTexture();
        if (mcDepth <= 0 || lod <= 0 || projection == null || Math.abs(projection.m22() + 1.0f) > 0.1f) {
            return;
        }
        STATE.capture();
        try {
            if (!build(mcDepth, lod, main.width, main.height)) {
                return;
            }
            GL43.glCopyImageSubData(mcDepth, GL11.GL_TEXTURE_2D, 0, 0, 0, 0,
                    shieldTex, GL11.GL_TEXTURE_2D, 0, 0, 0, 0, builtWidth, builtHeight, 1);
            shielded = true;
            shieldRuns++;
            preparePass(depthFbo);
            GL11.glColorMask(false, false, false, false);
            GL11.glDepthMask(true);
            GL11.glDepthFunc(GL11.GL_ALWAYS);
            bind(FIRST_UNIT, lod);
            bind(SECOND_UNIT, shieldTex);
            GL20.glUniform1i(uMode, 2);
            bind(MASK_UNIT, subMaskTex);
            GL20.glUniform1i(uUseMask, maskClearedThisFrame ? 1 : 0);
            GL20.glUniform1f(uLodM22, SSRDState.DH_DEPTH_M22);
            GL20.glUniform1f(uLodM32, SSRDState.DH_DEPTH_M32);
            GL20.glUniform1f(uMcNear, projection.m32() / (projection.m22() - 1.0f));
            // past the farthest vanilla section, with a margin for chunk corners
            GL20.glUniform1f(uMinDist, ShaderFar.vanillaFar() + 24.0f);
            GL20.glUniform2f(uInvProj, 1.0f / projection.m00(), 1.0f / projection.m11());
            GL20.glUniform2f(uViewport, builtWidth, builtHeight);
            org.joml.Matrix3f viewToWorld = new org.joml.Matrix3f().rotation(mc.gameRenderer.getMainCamera().rotation());
            try (MemoryStack stack = MemoryStack.stackPush()) {
                GL20.glUniformMatrix3fv(uViewToWorld, false, viewToWorld.get(stack.mallocFloat(9)));
            }
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
        } finally {
            STATE.restore();
        }
    }

    /** After DH's vanilla fade: the real depth back. */
    public static void shieldEnd() {
        if (!shielded) {
            return;
        }
        shielded = false;
        int mcDepth = Minecraft.getInstance().getMainRenderTarget().getDepthTextureId();
        if (mcDepth == builtDepthTex) {
            GL43.glCopyImageSubData(shieldTex, GL11.GL_TEXTURE_2D, 0, 0, 0, 0,
                    mcDepth, GL11.GL_TEXTURE_2D, 0, 0, 0, 0, builtWidth, builtHeight, 1);
        }
    }

    /** Before Sable draws a sub-level layer: remember the depth so the end can see which pixels it drew. */
    public static void maskBegin() {
        maskActive = false;
        if (!wantMask()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        RenderTarget main = mc.getMainRenderTarget();
        int mcDepth = main.getDepthTextureId();
        int lod = DhLodDepth.depthTexture();
        if (mcDepth <= 0 || lod <= 0) {
            return;
        }
        STATE.capture();
        try {
            if (!build(mcDepth, lod, main.width, main.height)) {
                return;
            }
            if (!maskClearedThisFrame) {
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, subMaskFbo);
                GL11.glColorMask(true, true, true, true);
                GL30.glClearBufferfv(GL11.GL_COLOR, 0, new float[] {0.0f, 0.0f, 0.0f, 0.0f});
                maskClearedThisFrame = true;
            }
            GL43.glCopyImageSubData(mcDepth, GL11.GL_TEXTURE_2D, 0, 0, 0, 0,
                    subBeforeTex, GL11.GL_TEXTURE_2D, 0, 0, 0, 0, builtWidth, builtHeight, 1);
            maskActive = true;
            maskRuns++;
        } finally {
            STATE.restore();
        }
    }

    /** After Sable drew the layer: mark every pixel whose depth changed. */
    public static void maskEnd() {
        if (!maskActive) {
            return;
        }
        maskActive = false;
        int mcDepth = Minecraft.getInstance().getMainRenderTarget().getDepthTextureId();
        if (mcDepth != builtDepthTex) {
            return;
        }
        STATE.capture();
        try {
            preparePass(subMaskFbo);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glColorMask(true, true, true, true);
            bind(FIRST_UNIT, mcDepth);
            bind(SECOND_UNIT, subBeforeTex);
            GL20.glUniform1i(uMode, 3);
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
        } finally {
            STATE.restore();
        }
    }

    // only while DH's vanilla fade is on, with no shaderpack, and a sub-level on screen closer than vanilla range ends
    private static boolean wantMask() {
        if (maskWantedChecked) {
            return maskWanted;
        }
        maskWantedChecked = true;
        maskWanted = false;
        if (!shieldEnabled || failed || !enabledSupport() || IrisAccess.packInUse() || !dhFadeOn()) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        var container = mc.level == null ? null : SubLevelContainer.getContainer(mc.level);
        if (container == null) {
            return false;
        }
        Vec3 eye = mc.gameRenderer.getMainCamera().getPosition();
        double reach = ShaderFar.vanillaFar() + 24.0;
        for (ClientSubLevel subLevel : container.getAllSubLevels()) {
            BoundingBox3dc box = subLevel.boundingBox();
            double x = Math.max(0, Math.max(box.minX() - eye.x, eye.x - box.maxX()));
            double z = Math.max(0, Math.max(box.minZ() - eye.z, eye.z - box.maxZ()));
            if (x * x + z * z < reach * reach && ShipView.onScreen(box, ShipView.PARTS)) {
                maskWanted = true;
                break;
            }
        }
        return maskWanted;
    }

    private static boolean enabledSupport() {
        if (!supportChecked) {
            supportChecked = true;
            supported = GL.getCapabilities().OpenGL43
                    && net.neoforged.fml.ModList.get().isLoaded("distanthorizons");
        }
        return supported;
    }

    // DH has no API for its vanilla fade setting: core config by reflection. unreadable counts as on
    private static boolean dhFadeOn() {
        if (fadeLookupFailed) {
            return true;
        }
        try {
            if (fadeField == null) {
                fadeField = Class.forName("com.seibel.distanthorizons.core.config.Config$Client$Advanced$Graphics$Quality")
                        .getField("vanillaFadeMode");
            }
            Object entry = fadeField.get(null);
            if (fadeGet == null) {
                fadeGet = entry.getClass().getMethod("get");
            }
            Object mode = fadeGet.invoke(entry);
            return mode == null || !"NONE".equals(mode.toString());
        } catch (Throwable t) {
            fadeLookupFailed = true;
            return true;
        }
    }

    private static boolean usable() {
        if (!supportChecked) {
            supportChecked = true;
            supported = GL.getCapabilities().OpenGL43
                    && net.neoforged.fml.ModList.get().isLoaded("distanthorizons");
        }
        if (!supported) {
            return false;
        }
        shaderPack = IrisAccess.packInUse();
        if (shaderPack && IrisAccess.shadowPass()) {
            return false;
        }
        DhLodDepth.bind();
        if (!DhLodDepth.fresh) {
            return false;
        }
        // with a pack: only when Iris draws LODs through it. without: DH's own projection must be known
        if (shaderPack ? !DhLodDepth.drawnThroughPack() : !SSRDState.DH_DEPTH_VALID) {
            return false;
        }
        // the gate shader maps depth as ndc = depth * 2 - 1
        return DHDepth.NEG_ONE_TO_POS_ONE.equals(DHDepth.depthRange()) && anyFarSubLevel();
    }

    // LODs only start past vanilla render distance, so nearer sub-levels cannot be behind one. off screen nothing needs sorting
    private static boolean anyFarSubLevel() {
        if (farChecked) {
            return anyFar;
        }
        farChecked = true;
        anyFar = false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return false;
        }
        var container = SubLevelContainer.getContainer(mc.level);
        if (container == null) {
            return false;
        }
        Vec3 eye = mc.gameRenderer.getMainCamera().getPosition();
        double far = ShaderFar.vanillaFar();
        for (ClientSubLevel subLevel : container.getAllSubLevels()) {
            BoundingBox3dc box = subLevel.boundingBox();
            double x = Math.max(Math.abs(box.minX() - eye.x), Math.abs(box.maxX() - eye.x));
            double y = Math.max(Math.abs(box.minY() - eye.y), Math.abs(box.maxY() - eye.y));
            double z = Math.max(Math.abs(box.minZ() - eye.z), Math.abs(box.maxZ() - eye.z));
            if (x * x + y * y + z * z > far * far && ShipView.onScreen(box, ShipView.PARTS)) {
                anyFar = true;
                break;
            }
        }
        return anyFar;
    }

    private static void preparePass(int framebuffer) {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        GL11.glViewport(0, 0, builtWidth, builtHeight);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL20.glUseProgram(program);
        GL30.glBindVertexArray(vao);
    }

    private static void drawLodDepth() {
        bind(FIRST_UNIT, lodTex);
        GL20.glUniform1i(uMode, 0);
        GL20.glUniform1f(uLodM22, lodM22);
        GL20.glUniform1f(uLodM32, lodM32);
        GL20.glUniform1f(uMcNear, mcNear);
        GL20.glUniform1f(uMinDist, minDist);
        GL20.glUniform1f(uBias, DEPTH_BIAS);
        GL20.glUniform2f(uInvProj, invProjX, invProjY);
        GL20.glUniform2f(uViewport, builtWidth, builtHeight);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
    }

    private static void bind(int unit, int texture) {
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL33.glBindSampler(unit, 0);
    }

    /** Program, textures and framebuffers for this depth texture and size. False when the gate cannot run. */
    private static boolean build(int mcDepth, int lod, int width, int height) {
        if (program == 0 && !buildProgram()) {
            return false;
        }
        if (lod != checkedLodTex || mcDepth != builtDepthTex || width != builtWidth || height != builtHeight) {
            // LOD depth is read per pixel: sizes must match
            bind(FIRST_UNIT, lod);
            if (GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH) != width
                    || GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT) != height) {
                checkedLodTex = 0;
                return false;
            }
            checkedLodTex = lod;
        }
        boolean same = mcDepth == builtDepthTex && width == builtWidth && height == builtHeight;
        if (same && attachedThisFrame) {
            return true;
        }

        bind(FIRST_UNIT, mcDepth);
        int format = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
        if (same && format == builtFormat) {
            // fullscreen, window size and GUI scale make a new depth texture that can get the old one's id and size: the
            // framebuffers would keep writing to the deleted one (user report 2026-12-26, ships gone against the sky)
            attachDepth(mcDepth);
            attachedThisFrame = true;
            return true;
        }
        if (GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH) != width
                || GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT) != height) {
            return false;
        }
        boolean stencil = format == GL30.GL_DEPTH24_STENCIL8 || format == GL30.GL_DEPTH32F_STENCIL8
                || format == GL30.GL_DEPTH_STENCIL;

        if (savedTex != 0) {
            GL11.glDeleteTextures(savedTex);
            GL11.glDeleteTextures(maskTex);
            GL11.glDeleteTextures(shieldTex);
            GL11.glDeleteTextures(subBeforeTex);
            GL11.glDeleteTextures(subMaskTex);
        }
        // same internal format as Minecraft's depth: glCopyImageSubData needs an exact match
        savedTex = GL11.glGenTextures();
        bind(FIRST_UNIT, savedTex);
        if (stencil) {
            int type = format == GL30.GL_DEPTH32F_STENCIL8 ? GL30.GL_FLOAT_32_UNSIGNED_INT_24_8_REV : GL30.GL_UNSIGNED_INT_24_8;
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, format, width, height, 0, GL30.GL_DEPTH_STENCIL, type, (ByteBuffer) null);
        } else {
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, format, width, height, 0, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, (ByteBuffer) null);
        }
        plainSampling();

        // own copy for the fade shield: the gate can be open, holding savedTex, during DH's opaque fade
        shieldTex = GL11.glGenTextures();
        bind(FIRST_UNIT, shieldTex);
        if (stencil) {
            int type = format == GL30.GL_DEPTH32F_STENCIL8 ? GL30.GL_FLOAT_32_UNSIGNED_INT_24_8_REV : GL30.GL_UNSIGNED_INT_24_8;
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, format, width, height, 0, GL30.GL_DEPTH_STENCIL, type, (ByteBuffer) null);
        } else {
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, format, width, height, 0, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, (ByteBuffer) null);
        }
        plainSampling();

        subBeforeTex = GL11.glGenTextures();
        bind(FIRST_UNIT, subBeforeTex);
        if (stencil) {
            int type = format == GL30.GL_DEPTH32F_STENCIL8 ? GL30.GL_FLOAT_32_UNSIGNED_INT_24_8_REV : GL30.GL_UNSIGNED_INT_24_8;
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, format, width, height, 0, GL30.GL_DEPTH_STENCIL, type, (ByteBuffer) null);
        } else {
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, format, width, height, 0, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, (ByteBuffer) null);
        }
        plainSampling();

        subMaskTex = GL11.glGenTextures();
        bind(FIRST_UNIT, subMaskTex);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_R8, width, height, 0, GL11.GL_RED, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        plainSampling();

        maskTex = GL11.glGenTextures();
        bind(FIRST_UNIT, maskTex);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_R8, width, height, 0, GL11.GL_RED, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        plainSampling();

        if (depthFbo == 0) {
            depthFbo = GL30.glGenFramebuffers();
            maskFbo = GL30.glGenFramebuffers();
            subMaskFbo = GL30.glGenFramebuffers();
        }
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, depthFbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, mcDepth, 0);
        GL11.glDrawBuffer(GL11.GL_NONE);
        GL11.glReadBuffer(GL11.GL_NONE);
        boolean complete = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) == GL30.GL_FRAMEBUFFER_COMPLETE;
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, maskFbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, maskTex, 0);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, mcDepth, 0);
        GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
        complete &= GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) == GL30.GL_FRAMEBUFFER_COMPLETE;
        // color only: the mask pass reads Minecraft's depth as a texture, so it must not be attached
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, subMaskFbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, subMaskTex, 0);
        GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
        complete &= GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) == GL30.GL_FRAMEBUFFER_COMPLETE;

        // prove the depth copy works for this format before trusting it with the frame
        while (GL11.glGetError() != GL11.GL_NO_ERROR) {
            // drop errors left by others
        }
        GL43.glCopyImageSubData(mcDepth, GL11.GL_TEXTURE_2D, 0, 0, 0, 0,
                savedTex, GL11.GL_TEXTURE_2D, 0, 0, 0, 0, width, height, 1);
        int error = GL11.glGetError();
        if (!complete || error != GL11.GL_NO_ERROR) {
            fail("depth format 0x" + Integer.toHexString(format) + " not usable (framebuffers complete: " + complete
                    + ", copy error: 0x" + Integer.toHexString(error) + ")");
            return false;
        }

        builtDepthTex = mcDepth;
        builtWidth = width;
        builtHeight = height;
        builtFormat = format;
        attachedThisFrame = true;
        return true;
    }

    private static void attachDepth(int mcDepth) {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, depthFbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, mcDepth, 0);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, maskFbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, mcDepth, 0);
    }

    // texelFetch still needs a complete texture: no mipmaps
    private static void plainSampling() {
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
    }

    private static boolean buildProgram() {
        int vertex = compile(GL20.GL_VERTEX_SHADER, VERTEX);
        int fragment = compile(GL20.GL_FRAGMENT_SHADER, FRAGMENT);
        if (vertex == 0 || fragment == 0) {
            return false;
        }
        int id = GL20.glCreateProgram();
        GL20.glAttachShader(id, vertex);
        GL20.glAttachShader(id, fragment);
        GL20.glLinkProgram(id);
        GL20.glDeleteShader(vertex);
        GL20.glDeleteShader(fragment);
        if (GL20.glGetProgrami(id, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            fail("program link: " + GL20.glGetProgramInfoLog(id));
            GL20.glDeleteProgram(id);
            return false;
        }
        program = id;
        vao = GL30.glGenVertexArrays();
        uMode = GL20.glGetUniformLocation(id, "uMode");
        uLodM22 = GL20.glGetUniformLocation(id, "uLodM22");
        uLodM32 = GL20.glGetUniformLocation(id, "uLodM32");
        uMcNear = GL20.glGetUniformLocation(id, "uMcNear");
        uMinDist = GL20.glGetUniformLocation(id, "uMinDist");
        uBias = GL20.glGetUniformLocation(id, "uBias");
        uInvProj = GL20.glGetUniformLocation(id, "uInvProj");
        uViewport = GL20.glGetUniformLocation(id, "uViewport");
        uViewToWorld = GL20.glGetUniformLocation(id, "uViewToWorld");
        uMask = GL20.glGetUniformLocation(id, "uMask");
        uUseMask = GL20.glGetUniformLocation(id, "uUseMask");
        GL20.glUseProgram(id);
        GL20.glUniform1i(GL20.glGetUniformLocation(id, "uFirst"), FIRST_UNIT);
        GL20.glUniform1i(GL20.glGetUniformLocation(id, "uSaved"), SECOND_UNIT);
        GL20.glUniform1i(GL20.glGetUniformLocation(id, "uMask"), MASK_UNIT);
        return true;
    }

    private static int compile(int type, String source) {
        int id = GL20.glCreateShader(type);
        GL20.glShaderSource(id, source);
        GL20.glCompileShader(id);
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            fail("shader compile: " + GL20.glGetShaderInfoLog(id));
            GL20.glDeleteShader(id);
            return 0;
        }
        return id;
    }

    private static void fail(String reason) {
        failed = true;
        com.mojang.logging.LogUtils.getLogger().error("SSRD: LOD depth gate turned off, {}", reason);
    }

    /** GL state the passes touch. Raw GL in, raw GL out, so Minecraft's state cache stays right. */
    private static final class State {
        private int drawFbo, readFbo, program, vao, activeTexture, depthFunc;
        private final int[] texture = new int[3];
        private final int[] sampler = new int[3];
        private final int[] viewport = new int[4];
        private final boolean[] colorMask = new boolean[4];
        private boolean depthTest, blend, cull, scissor, depthMask;

        void capture() {
            drawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
            readFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
            program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
            vao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
            activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            for (int unit = 0; unit < 3; unit++) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
                texture[unit] = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
                sampler[unit] = GL11.glGetInteger(GL33.GL_SAMPLER_BINDING);
            }
            depthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
            depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
            depthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
            blend = GL11.glIsEnabled(GL11.GL_BLEND);
            cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
            scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer box = stack.mallocInt(4);
                GL11.glGetIntegerv(GL11.GL_VIEWPORT, box);
                box.get(0, viewport);
                ByteBuffer mask = stack.malloc(4);
                GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, mask);
                for (int i = 0; i < 4; i++) {
                    colorMask[i] = mask.get(i) != 0;
                }
            }
        }

        void restore() {
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFbo);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFbo);
            GL20.glUseProgram(program);
            GL30.glBindVertexArray(vao);
            for (int unit = 0; unit < 3; unit++) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture[unit]);
                GL33.glBindSampler(unit, sampler[unit]);
            }
            GL13.glActiveTexture(activeTexture);
            GL11.glDepthFunc(depthFunc);
            GL11.glDepthMask(depthMask);
            set(GL11.GL_DEPTH_TEST, depthTest);
            set(GL11.GL_BLEND, blend);
            set(GL11.GL_CULL_FACE, cull);
            set(GL11.GL_SCISSOR_TEST, scissor);
            GL11.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            GL11.glColorMask(colorMask[0], colorMask[1], colorMask[2], colorMask[3]);
        }

        private static void set(int capability, boolean on) {
            if (on) {
                GL11.glEnable(capability);
            } else {
                GL11.glDisable(capability);
            }
        }
    }
}
