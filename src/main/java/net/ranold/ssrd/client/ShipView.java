package net.ranold.ssrd.client;

import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.render.vanilla.VanillaChunkedSubLevelRenderData;
import dev.ryanhcode.sable.sublevel.render.vanilla.VanillaSingleSubLevelRenderData;
import java.util.List;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.world.phys.Vec3;
import net.ranold.ssrd.SSRDState;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector4f;

/**
 * Which sub-levels can reach the screen, so the full-screen depth passes are skipped when none can. Any doubt counts as
 * visible. Render thread only.
 */
public final class ShipView {
    // off switch: -Dssrd.skipOffScreen=false. the feature check flips it too
    public static volatile boolean enabled = !"false".equals(System.getProperty("ssrd.skipOffScreen"));
    // blocks added around the box. BLOCKS: only the hull matters, covers a fast ship's last tick of movement.
    // PARTS: propellers and other contraptions reach past the hull
    static final double BLOCKS = 16.0, PARTS = 64.0;
    private static boolean layersUnknown;

    private ShipView() {}

    /** False only when the whole box, grown by margin blocks, is outside one side of the view or behind the camera. */
    public static boolean onScreen(BoundingBox3dc box, double margin) {
        Matrix4f projection = SSRDState.LEVEL_PROJ_MATRIX;
        if (!enabled || projection == null) {
            return true;
        }
        Camera camera = Minecraft.getInstance().gameRenderer.getMainCamera();
        Vec3 eye = camera.getPosition();
        Quaternionf view = camera.rotation().conjugate(new Quaternionf());
        // sides every corner so far is outside of: left, right, bottom, top, behind
        int outside = 31;
        Vector4f clip = new Vector4f();
        for (int i = 0; i < 8 && outside != 0; i++) {
            clip.set((float) (((i & 1) != 0 ? box.maxX() + margin : box.minX() - margin) - eye.x),
                    (float) (((i & 2) != 0 ? box.maxY() + margin : box.minY() - margin) - eye.y),
                    (float) (((i & 4) != 0 ? box.maxZ() + margin : box.minZ() - margin) - eye.z), 1.0f);
            view.transform(clip);
            projection.transform(clip);
            outside &= (clip.x < -clip.w ? 1 : 0) | (clip.x > clip.w ? 2 : 0) | (clip.y < -clip.w ? 4 : 0)
                    | (clip.y > clip.w ? 8 : 0) | (clip.w <= 0.0f ? 16 : 0);
        }
        return outside == 0;
    }

    /**
     * Fills out with the sub-levels on screen that have blocks in this layer, in Sable's draw order. False when that
     * cannot be told (older Sable).
     */
    public static boolean inLayer(Iterable<ClientSubLevel> subLevels, RenderType layer, List<ClientSubLevel> out) {
        out.clear();
        if (layersUnknown) {
            return false;
        }
        try {
            for (ClientSubLevel subLevel : subLevels) {
                if (!onScreen(subLevel.boundingBox(), BLOCKS)
                        || !(subLevel.getRenderData() instanceof VanillaChunkedSubLevelRenderData data)) {
                    continue;
                }
                for (SectionRenderDispatcher.RenderSection section : data.allRenderSections()) {
                    if (!section.getCompiled().isEmpty(layer)) {
                        out.add(subLevel);
                        break;
                    }
                }
            }
            return true;
        } catch (LinkageError e) {
            // Sable version without these classes
            layersUnknown = true;
            out.clear();
            return false;
        }
    }

    /** Any single-block sub-level on screen? */
    public static boolean drawsSingleBlocks(Iterable<ClientSubLevel> subLevels) {
        if (!enabled || layersUnknown) {
            return true;
        }
        try {
            for (ClientSubLevel subLevel : subLevels) {
                if (subLevel.getRenderData() instanceof VanillaSingleSubLevelRenderData && onScreen(subLevel.boundingBox(), BLOCKS)) {
                    return true;
                }
            }
            return false;
        } catch (LinkageError e) {
            layersUnknown = true;
            return true;
        }
    }
}
