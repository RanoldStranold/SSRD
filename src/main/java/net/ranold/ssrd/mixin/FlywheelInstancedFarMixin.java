package net.ranold.ssrd.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.Comparator;
import java.util.List;
import net.ranold.ssrd.client.FarFlywheel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Flywheel instancing backend: far sub-level draws last, inside one private-depth swap (FarFlywheel). Gated by SSRDMixinPlugin. */
@Mixin(targets = "dev.engine_room.flywheel.backend.engine.instancing.InstancedDrawManager", remap = false)
public abstract class FlywheelInstancedFarMixin {

    @Shadow private boolean needSort;

    @Unique private int ssd$generation = -1;

    @Inject(method = "render", at = @At("HEAD"))
    private void ssd$resortWhenFarChanges(CallbackInfo ci) {
        int generation = FarFlywheel.generation();
        if (generation != this.ssd$generation) {
            this.ssd$generation = generation;
            this.needSort = true;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @WrapOperation(method = "render", at = @At(value = "INVOKE", target = "Ljava/util/List;sort(Ljava/util/Comparator;)V"))
    private void ssd$farLast(List list, Comparator comparator, Operation<Void> original) {
        Comparator<Object> far = Comparator.comparing(FarFlywheel::farInstancedDraw);
        original.call(list, far.thenComparing(comparator));
    }

    @WrapOperation(method = "submitDraws", at = @At(value = "INVOKE",
            target = "Ldev/engine_room/flywheel/backend/engine/instancing/InstancedDraw;render(Ldev/engine_room/flywheel/backend/gl/TextureBuffer;)V"))
    private void ssd$openAtFirstFar(@Coerce Object draw, @Coerce Object texture, Operation<Void> original) {
        if (FarFlywheel.farInstancedDraw(draw)) {
            FarFlywheel.openPass();
        }
        original.call(draw, texture);
    }

    @Inject(method = "submitDraws", at = @At("TAIL"))
    private void ssd$closePass(CallbackInfo ci) {
        FarFlywheel.closePass();
    }
}
