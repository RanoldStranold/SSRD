package net.ranold.ssrd.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.Comparator;
import java.util.List;
import net.ranold.ssrd.client.FarFlywheel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Flywheel indirect backend: far sub-level draws sorted last and split into their own multi-draws, drawn inside one
 * private-depth swap per culling group (FarFlywheel). Gated by SSRDMixinPlugin.
 */
@Mixin(targets = "dev.engine_room.flywheel.backend.engine.indirect.IndirectCullingGroup", remap = false)
public abstract class FlywheelIndirectFarMixin {

    @Shadow private boolean needsDrawSort;

    @Shadow @Final private List<?> indirectDraws;

    @Unique private int ssd$generation = -1;

    @Inject(method = "upload", at = @At("HEAD"))
    private void ssd$resortWhenFarChanges(CallbackInfo ci) {
        int generation = FarFlywheel.generation();
        if (generation != this.ssd$generation) {
            this.ssd$generation = generation;
            this.needsDrawSort = true;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @WrapOperation(method = "sortDraws", at = @At(value = "INVOKE", target = "Ljava/util/List;sort(Ljava/util/Comparator;)V"))
    private void ssd$farLast(List list, Comparator comparator, Operation<Void> original) {
        Comparator<Object> far = Comparator.comparing(FarFlywheel::farIndirectDraw);
        original.call(list, far.thenComparing(comparator));
    }

    // a multi-draw must be all far or all near
    @Inject(method = "incompatibleDraws", at = @At("RETURN"), cancellable = true)
    private void ssd$splitFar(@Coerce Object first, @Coerce Object second, CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ() && FarFlywheel.farIndirectDraw(first) != FarFlywheel.farIndirectDraw(second)) {
            cir.setReturnValue(true);
        }
    }

    @WrapOperation(method = "submitSolid", at = @At(value = "INVOKE",
            target = "Ldev/engine_room/flywheel/backend/engine/indirect/IndirectCullingGroup$MultiDraw;submit(Ldev/engine_room/flywheel/backend/gl/shader/GlProgram;)V"))
    private void ssd$openAtFirstFar(@Coerce Object multiDraw, @Coerce Object program, Operation<Void> original) {
        if (FarFlywheel.farMultiDraw(multiDraw, this.indirectDraws)) {
            FarFlywheel.openPass();
        }
        original.call(multiDraw, program);
    }

    @Inject(method = "submitSolid", at = @At("TAIL"))
    private void ssd$closePass(CallbackInfo ci) {
        FarFlywheel.closePass();
    }
}
