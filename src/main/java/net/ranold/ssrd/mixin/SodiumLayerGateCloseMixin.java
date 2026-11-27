package net.ranold.ssrd.mixin;

import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.minecraft.client.renderer.RenderType;
import net.ranold.ssrd.client.LodDepthGate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// priority above Sable's (1000): this TAIL runs after Sable drew the sub-levels
@Mixin(value = SodiumWorldRenderer.class, remap = false, priority = 1100)
public class SodiumLayerGateCloseMixin {

    @Inject(method = "drawChunkLayer", at = @At("TAIL"))
    private void ssd$closeLodGate(RenderType renderLayer, ChunkRenderMatrices matrices, double x, double y, double z, CallbackInfo ci) {
        if (renderLayer == RenderType.translucent()) {
            LodDepthGate.end();
        }
    }
}
