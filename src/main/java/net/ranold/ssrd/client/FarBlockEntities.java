package net.ranold.ssrd.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexSorting;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * Block entities on far sub-levels (boilers, chests): collected apart from vanilla's buffer and drawn once inside the
 * private depth (SubLevelDepth), so they test against their ship at full precision. Render thread only.
 */
public final class FarBlockEntities {
    public static boolean enabled = !"false".equals(System.getProperty("ssrd.farBlockEntities"));
    static final Source SOURCE = new Source();
    // far and on screen, per sub-level, cleared every frame
    private static final Map<ClientSubLevel, Boolean> FAR = new IdentityHashMap<>();
    public static int drawn;
    // true while Sable draws one sub-level block entity: only those get the Sub-Level Distance (BlockEntityRendererMixin)
    public static boolean onSubLevel;
    // only from the start of the level to draw(): Aeronautics draws ships again after it (End sea shadow, diagram)
    private static boolean collecting;

    private FarBlockEntities() {}

    public static void newFrame() {
        FAR.clear();
        collecting = true;
    }

    /** Where Sable sends this block entity's vertices: SSRD's source when its sub-level is far, else vanilla's. */
    public static MultiBufferSource.BufferSource route(BlockEntity blockEntity, MultiBufferSource.BufferSource vanilla) {
        // packs draw block entities with their own programs and uniforms: not handled yet
        if (!collecting || !enabled || IrisAccess.packInUse() || !SubLevelDepth.usable()) {
            return vanilla;
        }
        ClientSubLevel subLevel = Sable.HELPER.getContainingClient(blockEntity);
        if (subLevel == null) {
            return vanilla;
        }
        Boolean far = FAR.get(subLevel);
        if (far == null) {
            BoundingBox3dc box = subLevel.boundingBox();
            Vec3 cam = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
            far = SubLevelDepth.isFar(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ(), cam.x, cam.y, cam.z)
                    && ShipView.onScreen(box, ShipView.PARTS);
            FAR.put(subLevel, far);
        }
        return far ? SOURCE : vanilla;
    }

    /** After vanilla's block entity flushes: draw what was collected, inside the private depth when it can open. */
    public static void draw() {
        collecting = false;
        if (!SOURCE.hasData()) {
            return;
        }
        if (!SubLevelDepth.openScreen()) {
            SOURCE.flush();
            return;
        }
        Matrix4f saved = new Matrix4f(RenderSystem.getProjectionMatrix());
        VertexSorting sorting = RenderSystem.getVertexSorting();
        RenderSystem.setProjectionMatrix(SubLevelDepth.toPrivate(saved, new Matrix4f()), sorting);
        LodDepthGate.maskBegin();
        try {
            drawn += SOURCE.flush();
        } finally {
            RenderSystem.setProjectionMatrix(saved, sorting);
            // first: the mask compares Minecraft's depth, which only closeScreen writes
            SubLevelDepth.closeScreen();
            LodDepthGate.maskEnd();
        }
    }

    // keeps every type's vertices until flush (vanilla's source draws a shared type as soon as another one is asked for)
    static final class Source extends MultiBufferSource.BufferSource {
        private final Map<RenderType, ByteBufferBuilder> buffers = new HashMap<>();
        private final Map<RenderType, BufferBuilder> started = new LinkedHashMap<>();

        Source() {
            super(new ByteBufferBuilder(256), new java.util.LinkedHashMap<>());
        }

        @Override
        public VertexConsumer getBuffer(RenderType type) {
            // strips must not join across calls; those few go the normal way
            if (!type.canConsolidateConsecutiveGeometry()) {
                return Minecraft.getInstance().renderBuffers().bufferSource().getBuffer(type);
            }
            BufferBuilder builder = started.get(type);
            if (builder == null) {
                ByteBufferBuilder bytes = buffers.computeIfAbsent(type, t -> new ByteBufferBuilder(t.bufferSize()));
                builder = new BufferBuilder(bytes, type.mode(), type.format());
                started.put(type, builder);
            }
            return builder;
        }

        // block entity renderers may end batches on the source they were given; drawing waits for flush
        @Override
        public void endLastBatch() {
        }

        @Override
        public void endBatch() {
        }

        @Override
        public void endBatch(RenderType type) {
        }

        boolean hasData() {
            return !started.isEmpty();
        }

        // opaque types first, sorted (translucent) ones after
        int flush() {
            int count = 0;
            for (int pass = 0; pass < 2; pass++) {
                for (Map.Entry<RenderType, BufferBuilder> entry : started.entrySet()) {
                    RenderType type = entry.getKey();
                    if (type.sortOnUpload() != (pass == 1)) {
                        continue;
                    }
                    MeshData mesh = entry.getValue().build();
                    if (mesh != null) {
                        if (type.sortOnUpload()) {
                            mesh.sortQuads(buffers.get(type), RenderSystem.getVertexSorting());
                        }
                        type.draw(mesh);
                        count++;
                    }
                }
            }
            started.clear();
            return count;
        }
    }
}
