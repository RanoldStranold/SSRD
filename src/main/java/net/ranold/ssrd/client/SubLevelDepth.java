package net.ranold.ssrd.client;

import com.mojang.blaze3d.shaders.Uniform;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.ranold.ssrd.SSRDState;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL43;

/**
 * Own depth buffer for far sub-levels (issues 71, 66). With near 0.05 one depth step is blocks wide past ~1000 blocks,
 * so a ship's own faces tie and back faces show through. One private depth for the whole frame: every far draw (all
 * layers, all ships) compares against the others at full precision. Render thread only.
 */
public final class SubLevelDepth {
    public static boolean enabled = !"false".equals(System.getProperty("ssrd.subLevelDepth"));
    // far ships of a layer share one swap. off (one swap per ship): -Dssrd.batchDepth=false
    public static boolean batch = !"false".equals(System.getProperty("ssrd.batchDepth"));
    // nearest view depth below this keeps Minecraft's depth: precision is fine there
    static final float MIN_DEPTH = 64.0f;
    // fixed private near for the whole frame, just under MIN_DEPTH so nothing drawn privately is clipped
    static final float PRIVATE_NEAR = 0.9f * MIN_DEPTH;
    // pixels added around the ship's screen box
    static final int PAD = 16;
    public static int swaps;

    // tex: private depth. prevTex: private depth before the current draw (finds drawn pixels).
    // snapTex: Minecraft depth right after SSRD's last write-back (finds what others drew since). Same format as Minecraft's.
    private static int tex, prevTex, snapTex, texFormat, snapFormat, texW, texH;
    private static int oldTex, point;
    // Minecraft depth texture the private depth belongs to this frame; 0 = not started this frame
    private static int frameTex;
    // pixel rectangles of the open swap, x y w h each
    private static int[] rects = new int[4];
    private static int rectCount;
    // the layer being drawn: its sub-levels on screen, in draw order
    private static final List<Planned> PLAN = new ArrayList<>();
    private static int planned, cursor;
    private static final List<float[]> BOXES = new ArrayList<>();
    private static final List<float[]> WHOLE = List.of(new float[] {-1, -1, 1, 1});
    private static final Vector4f CLIP = new Vector4f();
    private static float mcNear, subNear;
    private static boolean swapped, failed;
    // glCopyImageSubData is OpenGL 4.3; macOS stops at 4.1. 0 = not checked yet
    private static int glSupport;
    private static final Matrix4f SAVED = new Matrix4f();
    private static final Matrix4f PRIVATE = new Matrix4f();

    private static int program, vao, uMode, uMcNear, uNear;

    private static final String VERTEX = """
            #version 330 core
            void main() {
                vec2 corner = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
            }
            """;

    // mode 0 (merge, private depth bound, GL_LESS): Minecraft depth where it changed since the snapshot, in the private mapping.
    // mode 1 (write-back, Minecraft depth bound): pixels the draw made nearer, in Minecraft's mapping.
    private static final String FRAGMENT = """
            #version 330 core
            uniform sampler2D uDepth;
            uniform sampler2D uCopy;
            uniform int uMode;
            uniform float uMcNear;
            uniform float uNear;
            void main() {
                ivec2 p = ivec2(gl_FragCoord.xy);
                float a = texelFetch(uDepth, p, 0).r;
                float b = texelFetch(uCopy, p, 0).r;
                if (uMode == 0) {
                    if (a == b) discard;
                    if (a >= 1.0) discard;
                    float z = uMcNear / (1.0 - a);
                    gl_FragDepth = z <= uNear ? 0.0 : 1.0 - uNear / z;
                } else {
                    if (!(a < b)) discard;
                    float z = uNear / (1.0 - a);
                    gl_FragDepth = 1.0 - uMcNear / z;
                }
            }
            """;

    private SubLevelDepth() {}

    /**
     * Before Sable draws a layer: which of its sub-levels are far, and where they are on screen. ships = the ones on screen
     * with blocks in this layer, in draw order; cam = Sable's camera position.
     */
    public static void beginLayer(List<ClientSubLevel> ships, double camX, double camY, double camZ) {
        planned = 0;
        cursor = 0;
        swapped = false;
        Matrix4f proj = SSRDState.SUBLEVEL_PROJ_MATRIX;
        // the sub-level projection must be this layer's (set by VanillaDispatcherMixin)
        if (!usable() || proj == null || !perspective(proj)) {
            return;
        }
        Quaternionf view = Minecraft.getInstance().gameRenderer.getMainCamera().rotation().conjugate(new Quaternionf());
        for (ClientSubLevel ship : ships) {
            if (planned == PLAN.size()) {
                PLAN.add(new Planned());
            }
            Planned entry = PLAN.get(planned);
            if (entry.set(ship, proj, view, camX, camY, camZ)) {
                planned++;
            }
        }
    }

    /**
     * Before one sub-level of the layer. Far ones in a row share one swap; a near one ends it, because it needs
     * Minecraft's depth.
     */
    public static void begin(ClientSubLevel ship, ShaderInstance shader) {
        int at = cursor;
        while (at < planned && PLAN.get(at).ship != ship) {
            at++;
        }
        if (at >= planned) {
            // nothing on screen in this layer, or a draw without a plan (orthographic)
            return;
        }
        cursor = at + 1;
        if (!PLAN.get(at).far) {
            finish(shader);
            return;
        }
        if (swapped || shader == null || shader.PROJECTION_MATRIX == null) {
            return;
        }
        BOXES.clear();
        for (int i = at; i < planned && PLAN.get(i).far && (batch || i == at); i++) {
            BOXES.add(PLAN.get(i).screen);
        }
        if (!open(BOXES)) {
            return;
        }
        Matrix4f proj = SSRDState.SUBLEVEL_PROJ_MATRIX;
        SAVED.set(proj);
        toPrivate(proj, PRIVATE);
        shader.PROJECTION_MATRIX.set(PRIVATE);
        shader.PROJECTION_MATRIX.upload();
        IrisUniforms.begin(shader, PRIVATE, subNear);
        swapped = true;
    }

    /** After one sub-level: the swap stays open for the next one. */
    public static void end(ShaderInstance shader) {
        if (!batch) {
            finish(shader);
        }
    }

    /** After Sable drew the layer. */
    public static void endLayer(ShaderInstance shader) {
        finish(shader);
        for (int i = 0; i < planned; i++) {
            PLAN.get(i).ship = null;
        }
        planned = 0;
        // the next draw may come without beginLayer: Iris shadows, Aeronautics' diagram and End sea (issue 74)
        cursor = 0;
    }

    // Minecraft depth back, then the ships' pixels written into it
    private static void finish(ShaderInstance shader) {
        if (!swapped) {
            return;
        }
        swapped = false;
        close();
        shader.PROJECTION_MATRIX.set(SAVED);
        shader.PROJECTION_MATRIX.upload();
        IrisUniforms.end(shader, SAVED);
    }

    private static final class Planned {
        ClientSubLevel ship;
        boolean far;
        // NDC: loX, loY, hiX, hiY
        final float[] screen = new float[4];

        // false when it does not reach the screen
        boolean set(ClientSubLevel ship, Matrix4f proj, Quaternionf view, double camX, double camY, double camZ) {
            BoundingBox3dc box = ship.boundingBox();
            float nearest = Float.MAX_VALUE;
            float loX = Float.MAX_VALUE, loY = Float.MAX_VALUE, hiX = -Float.MAX_VALUE, hiY = -Float.MAX_VALUE;
            for (int i = 0; i < 8; i++) {
                CLIP.set((float) (((i & 1) != 0 ? box.maxX() : box.minX()) - camX),
                        (float) (((i & 2) != 0 ? box.maxY() : box.minY()) - camY),
                        (float) (((i & 4) != 0 ? box.maxZ() : box.minZ()) - camZ), 1.0f);
                view.transform(CLIP);
                nearest = Math.min(nearest, -CLIP.z);
                proj.transform(CLIP);
                loX = Math.min(loX, CLIP.x / CLIP.w);
                hiX = Math.max(hiX, CLIP.x / CLIP.w);
                loY = Math.min(loY, CLIP.y / CLIP.w);
                hiY = Math.max(hiY, CLIP.y / CLIP.w);
            }
            this.ship = ship;
            this.far = nearest >= MIN_DEPTH;
            screen[0] = loX;
            screen[1] = loY;
            screen[2] = hiX;
            screen[3] = hiY;
            // the screen box only means something with every corner in front
            return !far || hiX >= -1 && loX <= 1 && hiY >= -1 && loY <= 1;
        }
    }

    /** True when the private depth may be used this frame (not in Iris's shadow pass, forward-Z perspective). */
    public static boolean usable() {
        return enabled && !failed && glSupported() && !IrisAccess.shadowPass() && SSRDState.PURE_PROJ_MATRIX != null
                && perspective(SSRDState.PURE_PROJ_MATRIX);
    }

    /** Whole sub-level at least MIN_DEPTH in front of the camera: only then may it draw with the private near. */
    public static boolean isFar(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                                double camX, double camY, double camZ) {
        Quaternionf view = Minecraft.getInstance().gameRenderer.getMainCamera().rotation().conjugate(new Quaternionf());
        Vector3f v = new Vector3f();
        for (int i = 0; i < 8; i++) {
            v.set((float) (((i & 1) != 0 ? maxX : minX) - camX), (float) (((i & 2) != 0 ? maxY : minY) - camY),
                    (float) (((i & 4) != 0 ? maxZ : minZ) - camZ));
            view.transform(v);
            if (-v.z < MIN_DEPTH) {
                return false;
            }
        }
        return true;
    }

    /** Private depth on the bound framebuffer for the whole screen; the caller draws with toPrivate projections. */
    public static boolean openScreen() {
        return usable() && open(WHOLE);
    }

    public static void closeScreen() {
        close();
    }

    /**
     * proj with its depth row replaced by an infinite-far one with the private near: z_clip = w - 2 * near, so window depth
     * is 1 - near / w. Built from the w row only, so it does not depend on proj's own near and far, and bob stays.
     */
    public static Matrix4f toPrivate(Matrix4f proj, Matrix4f out) {
        out.set(proj);
        out.m02(proj.m03());
        out.m12(proj.m13());
        out.m22(proj.m23());
        out.m32(proj.m33() - 2.0f * PRIVATE_NEAR);
        return out;
    }

    private static boolean glSupported() {
        if (glSupport == 0) {
            glSupport = org.lwjgl.opengl.GL.getCapabilities().glCopyImageSubData != 0L ? 1 : -1;
        }
        return glSupport > 0;
    }

    private static boolean perspective(Matrix4f proj) {
        Matrix4f pure = SSRDState.PURE_PROJ_MATRIX;
        return pure != null && Math.abs(proj.m33()) <= 0.5f && Math.abs(pure.m22() + 1.0f) <= 0.1f;
    }

    // private depth attached to the bound framebuffer, Minecraft depth merged into it inside the NDC boxes, then saved as prevTex
    private static boolean open(List<float[]> boxes) {
        if (!attach()) {
            return false;
        }
        if (!toPixels(boxes)) {
            detach();
            return false;
        }
        Matrix4f pure = SSRDState.PURE_PROJ_MATRIX;
        mcNear = pure.m32() / (pure.m22() - 1.0f);
        subNear = PRIVATE_NEAR;
        if (frameTex != oldTex && !startFrame()) {
            detach();
            return false;
        }
        if (!pass(0)) {
            detach();
            return false;
        }
        copy(tex, prevTex);
        swaps++;
        return true;
    }

    // Minecraft depth back on the framebuffer, pixels drawn nearer written into it, snapshot for the next merge
    private static void close() {
        detach();
        pass(1);
        copy(oldTex, snapTex);
    }

    private static void copy(int from, int to) {
        for (int i = 0; i < rectCount * 4; i += 4) {
            GL43.glCopyImageSubData(from, GL11.GL_TEXTURE_2D, 0, rects[i], rects[i + 1], 0,
                    to, GL11.GL_TEXTURE_2D, 0, rects[i], rects[i + 1], 0, rects[i + 2], rects[i + 3], 1);
        }
    }

    // NDC boxes to pixel rectangles in the attachment (Iris targets can differ from the window). overlaps are harmless
    // (every pass gives the same result twice), but once they add up to more than their common box, that box is cheaper
    private static boolean toPixels(List<float[]> boxes) {
        if (rects.length < boxes.size() * 4) {
            rects = new int[boxes.size() * 8];
        }
        rectCount = 0;
        long area = 0;
        int x0 = texW, y0 = texH, x1 = 0, y1 = 0;
        for (float[] box : boxes) {
            int x = Math.max(0, (int) Math.floor((box[0] * 0.5f + 0.5f) * texW) - PAD);
            int y = Math.max(0, (int) Math.floor((box[1] * 0.5f + 0.5f) * texH) - PAD);
            int w = Math.min(texW, (int) Math.ceil((box[2] * 0.5f + 0.5f) * texW) + PAD) - x;
            int h = Math.min(texH, (int) Math.ceil((box[3] * 0.5f + 0.5f) * texH) + PAD) - y;
            if (w <= 0 || h <= 0) {
                continue;
            }
            int i = rectCount++ * 4;
            rects[i] = x;
            rects[i + 1] = y;
            rects[i + 2] = w;
            rects[i + 3] = h;
            area += (long) w * h;
            x0 = Math.min(x0, x);
            y0 = Math.min(y0, y);
            x1 = Math.max(x1, x + w);
            y1 = Math.max(y1, y + h);
        }
        if (rectCount > 1 && area >= (long) (x1 - x0) * (y1 - y0)) {
            rectCount = 1;
            rects[0] = x0;
            rects[1] = y0;
            rects[2] = x1 - x0;
            rects[3] = y1 - y0;
        }
        return rectCount > 0;
    }

    /** Level render start: the private depth is rebuilt on the first far draw of the frame. */
    public static void newFrame() {
        frameTex = 0;
        FarBlockEntities.newFrame();
        FarFlywheel.newFrame();
    }

    // first far draw this frame (or Minecraft's depth texture changed): private depth all far (1), snapshot all 0, a value
    // Minecraft depth never holds, so the first merge takes every pixel. Private depth is attached on entry.
    private static boolean startFrame() {
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        boolean depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glDepthMask(true);
        GL11.glClearDepth(1.0);
        GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
        GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, point, GL11.GL_TEXTURE_2D, snapTex, 0);
        GL11.glClearDepth(0.0);
        GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glClearDepth(1.0);
        GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, point, GL11.GL_TEXTURE_2D, tex, 0);
        GL11.glDepthMask(depthMask);
        set(GL11.GL_SCISSOR_TEST, scissor);
        frameTex = oldTex;
        return true;
    }

    // swaps the bound framebuffer's depth for the private one
    private static boolean attach() {
        int fbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        if (fbo == 0) {
            return false;
        }
        int type = GL30.glGetFramebufferAttachmentParameteri(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT,
                GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE);
        if (type != GL11.GL_TEXTURE) {
            return false;
        }
        oldTex = GL30.glGetFramebufferAttachmentParameteri(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT,
                GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
        int stencilType = GL30.glGetFramebufferAttachmentParameteri(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_STENCIL_ATTACHMENT,
                GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE);
        boolean stencil = stencilType == GL11.GL_TEXTURE && GL30.glGetFramebufferAttachmentParameteri(GL30.GL_DRAW_FRAMEBUFFER,
                GL30.GL_STENCIL_ATTACHMENT, GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME) == oldTex;
        point = stencil ? GL30.GL_DEPTH_STENCIL_ATTACHMENT : GL30.GL_DEPTH_ATTACHMENT;
        int format = stencil ? GL30.GL_DEPTH32F_STENCIL8 : GL30.GL_DEPTH_COMPONENT32F;

        int active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int bound = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, oldTex);
        int w = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
        int h = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
        int mcFormat = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
        if (tex == 0 || texW != w || texH != h || texFormat != format || snapFormat != mcFormat) {
            if (tex != 0) {
                GL11.glDeleteTextures(tex);
                GL11.glDeleteTextures(prevTex);
                GL11.glDeleteTextures(snapTex);
            }
            tex = makeDepth(format, w, h);
            prevTex = makeDepth(format, w, h);
            // same format as Minecraft's depth: glCopyImageSubData needs matching formats
            snapTex = makeDepth(mcFormat, w, h);
            texW = w;
            texH = h;
            texFormat = format;
            snapFormat = mcFormat;
            frameTex = 0;
        }
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, bound);
        GL13.glActiveTexture(active);
        if (w <= 0 || h <= 0) {
            return false;
        }
        GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, point, GL11.GL_TEXTURE_2D, tex, 0);
        return true;
    }

    private static void detach() {
        GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, point, GL11.GL_TEXTURE_2D, oldTex, 0);
    }

    private static int makeDepth(int format, int w, int h) {
        int id = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL30.GL_TEXTURE_COMPARE_MODE, GL11.GL_NONE);
        boolean stencil = format == GL30.GL_DEPTH24_STENCIL8 || format == GL30.GL_DEPTH32F_STENCIL8 || format == GL30.GL_DEPTH_STENCIL;
        if (stencil) {
            int type = format == GL30.GL_DEPTH32F_STENCIL8 ? GL30.GL_FLOAT_32_UNSIGNED_INT_24_8_REV : GL30.GL_UNSIGNED_INT_24_8;
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, format, w, h, 0, GL30.GL_DEPTH_STENCIL, type, (ByteBuffer) null);
        } else {
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, format, w, h, 0, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, (ByteBuffer) null);
        }
        return id;
    }

    // which 0: merge Minecraft depth into the private one. which 1: write drawn pixels back into Minecraft depth.
    // raw GL in and out like LodDepthGate so Minecraft's state cache stays right; scissored to the ships' screen boxes
    private static boolean pass(int which) {
        if (program == 0 && !build()) {
            return false;
        }
        int prog = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int vaoBound = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        int[] texBound = new int[2];
        int[] samplerBound = new int[2];
        for (int unit = 0; unit < 2; unit++) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
            texBound[unit] = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            samplerBound[unit] = GL11.glGetInteger(GL33.GL_SAMPLER_BINDING);
        }
        int depthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
        boolean depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        boolean depthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        int[] scissorBox = new int[4];
        GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, scissorBox);
        int[] viewport = new int[4];
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
        ByteBuffer colorMask = ByteBuffer.allocateDirect(4);
        GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, colorMask);

        GL20.glUseProgram(program);
        GL30.glBindVertexArray(vao);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, which == 0 ? oldTex : tex);
        GL33.glBindSampler(0, 0);
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, which == 0 ? snapTex : prevTex);
        GL33.glBindSampler(1, 0);
        GL20.glUniform1i(uMode, which);
        GL20.glUniform1f(uMcNear, mcNear);
        GL20.glUniform1f(uNear, subNear);
        GL11.glViewport(0, 0, texW, texH);
        GL11.glEnable(GL11.GL_SCISSOR_TEST);
        GL11.glColorMask(false, false, false, false);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        // merge keeps the nearer of private and Minecraft depth
        GL11.glDepthFunc(which == 0 ? GL11.GL_LESS : GL11.GL_ALWAYS);
        GL11.glDepthMask(true);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_CULL_FACE);
        for (int i = 0; i < rectCount * 4; i += 4) {
            GL11.glScissor(rects[i], rects[i + 1], rects[i + 2], rects[i + 3]);
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
        }

        GL20.glUseProgram(prog);
        GL30.glBindVertexArray(vaoBound);
        for (int unit = 0; unit < 2; unit++) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texBound[unit]);
            GL33.glBindSampler(unit, samplerBound[unit]);
        }
        GL13.glActiveTexture(active);
        GL11.glDepthFunc(depthFunc);
        GL11.glDepthMask(depthMask);
        set(GL11.GL_DEPTH_TEST, depthTest);
        set(GL11.GL_BLEND, blend);
        set(GL11.GL_CULL_FACE, cull);
        set(GL11.GL_SCISSOR_TEST, scissor);
        GL11.glScissor(scissorBox[0], scissorBox[1], scissorBox[2], scissorBox[3]);
        GL11.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
        GL11.glColorMask(colorMask.get(0) != 0, colorMask.get(1) != 0, colorMask.get(2) != 0, colorMask.get(3) != 0);
        return true;
    }

    private static boolean build() {
        int vs = compile(GL20.GL_VERTEX_SHADER, VERTEX), fs = compile(GL20.GL_FRAGMENT_SHADER, FRAGMENT);
        if (vs == 0 || fs == 0) {
            failed = true;
            return false;
        }
        int id = GL20.glCreateProgram();
        GL20.glAttachShader(id, vs);
        GL20.glAttachShader(id, fs);
        GL20.glLinkProgram(id);
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);
        if (GL20.glGetProgrami(id, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            com.mojang.logging.LogUtils.getLogger().error("SSRD sub-level depth link failed: {}", GL20.glGetProgramInfoLog(id));
            failed = true;
            return false;
        }
        int prog = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        program = id;
        vao = GL30.glGenVertexArrays();
        uMode = GL20.glGetUniformLocation(id, "uMode");
        uMcNear = GL20.glGetUniformLocation(id, "uMcNear");
        uNear = GL20.glGetUniformLocation(id, "uNear");
        GL20.glUseProgram(id);
        GL20.glUniform1i(GL20.glGetUniformLocation(id, "uDepth"), 0);
        GL20.glUniform1i(GL20.glGetUniformLocation(id, "uCopy"), 1);
        GL20.glUseProgram(prog);
        return true;
    }

    private static int compile(int type, String source) {
        int id = GL20.glCreateShader(type);
        GL20.glShaderSource(id, source);
        GL20.glCompileShader(id);
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            com.mojang.logging.LogUtils.getLogger().error("SSRD sub-level depth compile failed: {}", GL20.glGetShaderInfoLog(id));
            GL20.glDeleteShader(id);
            return 0;
        }
        return id;
    }

    private static void set(int capability, boolean on) {
        if (on) {
            GL11.glEnable(capability);
        } else {
            GL11.glDisable(capability);
        }
    }

    /**
     * Pack programs also read ProjMatInverse (set once in Iris's ExtendedShader.apply()), the per-frame
     * gbufferProjection(Inverse) and near (fixed 0.05). Set to the private projection for the draw, then restored.
     */
    static final class IrisUniforms {
        private static final Map<ShaderInstance, int[]> LOCATIONS = new WeakHashMap<>();
        private static final float[] SAVED_PROJ = new float[16], SAVED_PROJ_INV = new float[16], SAVED_NEAR = new float[1];
        private static final float[] TMP = new float[16];
        private static Field projInvField;
        private static boolean projInvMissing;
        private static boolean active;
        private static int[] loc;

        private IrisUniforms() {}

        static void begin(ShaderInstance shader, Matrix4f proj, float near) {
            active = false;
            if (!IrisAccess.packInUse()) {
                return;
            }
            int programId = shader.getId();
            loc = LOCATIONS.get(shader);
            if (loc == null || loc[3] != programId) {
                loc = new int[] {GL20.glGetUniformLocation(programId, "gbufferProjection"),
                        GL20.glGetUniformLocation(programId, "gbufferProjectionInverse"),
                        GL20.glGetUniformLocation(programId, "near"), programId};
                LOCATIONS.put(shader, loc);
            }
            Matrix4f inv = new Matrix4f(proj).invert();
            if (loc[0] >= 0) {
                GL20.glGetUniformfv(programId, loc[0], SAVED_PROJ);
                GL20.glUniformMatrix4fv(loc[0], false, proj.get(TMP));
            }
            if (loc[1] >= 0) {
                GL20.glGetUniformfv(programId, loc[1], SAVED_PROJ_INV);
                GL20.glUniformMatrix4fv(loc[1], false, inv.get(TMP));
            }
            if (loc[2] >= 0) {
                GL20.glGetUniformfv(programId, loc[2], SAVED_NEAR);
                GL20.glUniform1f(loc[2], near);
            }
            Uniform projInv = projectionInverse(shader);
            if (projInv != null) {
                projInv.set(inv);
                projInv.upload();
            }
            active = true;
        }

        static void end(ShaderInstance shader, Matrix4f restored) {
            if (!active) {
                return;
            }
            active = false;
            if (loc[0] >= 0) {
                GL20.glUniformMatrix4fv(loc[0], false, SAVED_PROJ);
            }
            if (loc[1] >= 0) {
                GL20.glUniformMatrix4fv(loc[1], false, SAVED_PROJ_INV);
            }
            if (loc[2] >= 0) {
                GL20.glUniform1f(loc[2], SAVED_NEAR[0]);
            }
            Uniform projInv = projectionInverse(shader);
            if (projInv != null) {
                projInv.set(new Matrix4f(restored).invert());
                projInv.upload();
            }
        }

        // Iris ExtendedShader.projectionInverse ("ProjMatInverse"), by reflection
        private static Uniform projectionInverse(ShaderInstance shader) {
            if (projInvMissing) {
                return null;
            }
            try {
                if (projInvField == null) {
                    Class<?> type = shader.getClass();
                    while (type != null && !type.getName().equals("net.irisshaders.iris.pipeline.programs.ExtendedShader")) {
                        type = type.getSuperclass();
                    }
                    if (type == null) {
                        return null;
                    }
                    projInvField = type.getDeclaredField("projectionInverse");
                    projInvField.setAccessible(true);
                }
                if (!projInvField.getDeclaringClass().isInstance(shader)) {
                    return null;
                }
                return (Uniform) projInvField.get(shader);
            } catch (ReflectiveOperationException | RuntimeException e) {
                projInvMissing = true;
                return null;
            }
        }
    }
}
