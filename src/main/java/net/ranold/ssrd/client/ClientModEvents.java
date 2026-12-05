package net.ranold.ssrd.client;

import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import net.ranold.ssrd.ClientConfigSyncPacket;
import net.ranold.ssrd.Config;


@EventBusSubscriber(modid = "ssrd", value = Dist.CLIENT)
public class ClientModEvents {
    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        net.neoforged.fml.ModList.get().getModContainerById("ssrd").ifPresent(container -> {
            container.registerExtensionPoint(IConfigScreenFactory.class, (c, lastScreen) -> new ConfigScreen(lastScreen));
        });

        NeoForge.EVENT_BUS.addListener(ClientModEvents::onLoggingIn);
        NeoForge.EVENT_BUS.addListener(ClientModEvents::onRegisterClientCommands);
        NeoForge.EVENT_BUS.addListener(ClientModEvents::onLoggingOut);
        if (DhHookWarning.active()) {
            NeoForge.EVENT_BUS.addListener(DhHookWarning::onScreenInit);
            NeoForge.EVENT_BUS.addListener(DhHookWarning::onLoggingIn);
        }
    }

    public static void onLoggingOut(net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut event) {
        net.ranold.ssrd.ssrd.serverMaxTrackingChunks = -1;
    }

    public static void onRegisterClientCommands(net.neoforged.neoforge.client.event.RegisterClientCommandsEvent event) {
        event.getDispatcher().register(net.minecraft.commands.Commands.literal("ssrd")
                .then(net.minecraft.commands.Commands.literal("config")
                        .executes(context -> {
                            Minecraft.getInstance().setScreen(new ConfigScreen(null));
                            return 1;
                        })
                )
        );
    }

    // once per login. the server keeps the range by player UUID, so respawn and dimension change need no resend
    public static void onLoggingIn(net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingIn event) {
        if (event.getPlayer().connection.hasChannel(ClientConfigSyncPacket.TYPE)) {
            net.neoforged.neoforge.network.PacketDistributor.sendToServer(new ClientConfigSyncPacket(Config.physicsRenderDistance));
        }
    }
}
