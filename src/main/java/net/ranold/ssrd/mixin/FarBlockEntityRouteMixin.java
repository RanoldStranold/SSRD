package net.ranold.ssrd.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.ranold.ssrd.client.FarBlockEntities;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Sable's per block entity draw: longer view distance, and far sub-levels go to FarBlockEntities. Applied only when Sable has this method (SSRDMixinPlugin). */
@Mixin(targets = "dev.ryanhcode.sable.mixinhelpers.sublevel_render.vanilla.VanillaSubLevelBlockEntityRenderer", remap = false)
public abstract class FarBlockEntityRouteMixin {

    @Inject(method = "renderSingleBE", at = @At("HEAD"))
    private void ssd$enter(CallbackInfo ci) {
        FarBlockEntities.onSubLevel = true;
    }

    @Inject(method = "renderSingleBE", at = @At("RETURN"))
    private void ssd$leave(CallbackInfo ci) {
        FarBlockEntities.onSubLevel = false;
    }

    // ordinal 0 only: the crumbling lambda's call is a separate method (breaking a block 64+ blocks away cannot happen)
    @Redirect(method = "renderSingleBE", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/RenderBuffers;bufferSource()Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;",
            ordinal = 0))
    private MultiBufferSource.BufferSource ssd$route(RenderBuffers buffers, BlockEntity blockEntity, PoseStack poseStack, float partialTick,
                                                      double camX, double camY, double camZ) {
        return FarBlockEntities.route(blockEntity, buffers.bufferSource());
    }
}
