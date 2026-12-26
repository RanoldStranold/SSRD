package net.ranold.ssrd;

public class SSRDState {
    public static final ThreadLocal<Boolean> IS_SUBLEVEL_RENDER = ThreadLocal.withInitial(() -> false);
    public static boolean SUBLEVELS_VISIBLE_THIS_FRAME = false;
    public static boolean DONE_DH_PASS = false;
    public static final ThreadLocal<Boolean> IS_DH_PASS = ThreadLocal.withInitial(() -> false);

    // level-pass projection, extended far plane + view-bob. null until first frame
    public static volatile org.joml.Matrix4f LEVEL_PROJ_MATRIX = null;

    // pre-bob projection. bobbed matrices have unusable m22/m32
    public static volatile org.joml.Matrix4f PURE_PROJ_MATRIX = null;

    // projection uploaded for the sub-level layer Sable is drawing (infinite far, bob kept). null outside it
    public static volatile org.joml.Matrix4f SUBLEVEL_PROJ_MATRIX = null;

    // depth row DH renders LODs with this frame (JOML m22, m32). set by DHRenderUtilProjMixin
    public static volatile float DH_DEPTH_M22;
    public static volatile float DH_DEPTH_M32;
    public static volatile boolean DH_DEPTH_VALID = false;
}
