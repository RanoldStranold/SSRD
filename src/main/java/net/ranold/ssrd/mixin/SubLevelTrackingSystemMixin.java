package net.ranold.ssrd.mixin;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.ranold.ssrd.ssrd;
import org.joml.Vector3dc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// force-loaded sub-levels get no extra range: tracking stays capped by the player's Sub-Level Distance
// and the server's ssrdMaxRenderDistance (issue 51, user decision 2026-11-17)
@Mixin(targets = "dev.ryanhcode.sable.sublevel.system.SubLevelTrackingSystem", remap = false)
public class SubLevelTrackingSystemMixin {

    @Inject(method = "shouldLoad", at = @At("HEAD"), cancellable = true)
    private void ssd$checkPlayerRequestedRange(Player player, Vector3dc entityPosition, CallbackInfoReturnable<Boolean> cir) {
        double distSq = entityPosition.distanceSquared(player.getX(), player.getY(), player.getZ());

        double range;
        if (player instanceof ServerPlayer sp) {
            Integer requestedChunks = ssrd.playerRequestedRanges.get(sp.getUUID());
            if (requestedChunks != null) {
                // Mod detected via packet
                range = requestedChunks * 16.0;
            } else if (sp.getServer() != null && sp.getServer().isSingleplayer()) {
                // Singleplayer always has the mod
                range = net.ranold.ssrd.Config.physicsTrackingRange;
            } else {
                // no SSRD on the client, or its packet is not here yet: never less than Sable alone
                range = Math.max(sp.requestedViewDistance() * 16.0,
                        dev.ryanhcode.sable.SableConfig.SUB_LEVEL_TRACKING_RANGE.getAsDouble());
            }
        } else {
            range = net.ranold.ssrd.Config.physicsTrackingRange;
        }

        cir.setReturnValue(distSq < range * range);
    }
}
