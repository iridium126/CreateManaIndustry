package com.iridium126.createmanaindustry.braid;

import io.wispforest.owo.config.ConfigSynchronizer;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.PacketFlow;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

@Mod("cmi_braid_compat")
public final class BraidCompat {
    public BraidCompat(IEventBus modBus) {
        modBus.addListener(EventPriority.LOWEST, BraidCompat::registerOwoConfigSync);
    }

    private static void registerOwoConfigSync(RegisterPayloadHandlersEvent event) {
        // This owo release ships the native synchronizer but never registers it.
        // Let a release that already provides the channel keep its own registration.
        if (NetworkRegistry.getCodec(ConfigSynchronizer.CONFIG_SYNC_CHANNEL,
                ConnectionProtocol.PLAY, PacketFlow.CLIENTBOUND) == null) {
            ConfigSynchronizer.register(event.registrar("1"));
        }
    }
}
