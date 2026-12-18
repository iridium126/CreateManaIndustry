package com.iridium126.createmanaindustry;

import com.iridium126.createmanaindustry.content.allaystorm.network.StormWaveUpdate;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormTraffic;

import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormRingPacket;
import com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets;
import com.iridium126.createmanaindustry.content.allaystorm.StormCargo;
import com.iridium126.createmanaindustry.content.allaystorm.StormConstruction;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormBlastImpulsePacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormBlastPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormRingReadyPacket;

import org.slf4j.Logger;

import com.iridium126.createmanaindustry.compat.hexcasting.CMIHexActions;
import com.iridium126.createmanaindustry.compat.hexcasting.CMISlatePatternRecipes;
import com.iridium126.createmanaindustry.compat.trickster.CMITricks;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import com.iridium126.createmanaindustry.infrastructure.config.ExperimentalStartup;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import com.iridium126.createmanaindustry.infrastructure.loading.OptionalModVersions;
import com.iridium126.createmanaindustry.content.burner.AllayBurnerBlock;
import com.iridium126.createmanaindustry.infrastructure.data.CMIRegistrate;
import com.iridium126.createmanaindustry.content.kinetics.kineticmanagenerator.KineticManaGeneratorBlock;
import com.simibubi.create.api.boiler.BoilerHeater;
import com.simibubi.create.api.stress.BlockStressValues;
import com.iridium126.createmanaindustry.content.kinetics.kineticmanagenerator.KineticManaGeneratorBlockEntity;
import com.iridium126.createmanaindustry.content.kinetics.kineticmanagenerator.KineticManaGeneratorTooltipModifier;
import com.mojang.logging.LogUtils;
import com.simibubi.create.foundation.item.ItemDescription;
import com.simibubi.create.foundation.item.KineticStats;
import com.simibubi.create.foundation.item.TooltipModifier;

import net.createmod.catnip.lang.FontHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;

import com.iridium126.createmanaindustry.dimension.AllvrServerHandler;
import com.iridium126.createmanaindustry.dimension.net.ClientboundAllvrBlockUpdatePacket;
import com.iridium126.createmanaindustry.dimension.net.ClientboundAllvrCubePacket;
import com.iridium126.createmanaindustry.dimension.net.ClientboundAllvrForgetCubePacket;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import com.iridium126.createmanaindustry.content.fluids.mist.network.ClientboundMistSyncPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormCenterPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormDamagePacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormPositionsPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormStatePacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormHitPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormPositionsPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormWaveContactPacket;

@Mod(CreateManaIndustry.MODID)
public class CreateManaIndustry {
    public static final String MODID = "createmanaindustry";
    public static final Logger LOGGER = LogUtils.getLogger();

    // ---- optional dependency flags (set in constructor) -------------------

    public static boolean TRICKSTER_ACTIVE = false;
    public static boolean BNB_ACTIVE = false;
    public static boolean HEX_ACTIVE = false;
    public static boolean ARS_ACTIVE = false;
    public static boolean IRIS_ACTIVE = false;
    public static boolean SABLE_ACTIVE = false;
    public static boolean SODIUM_ACTIVE = false;

    /**
     * Data generation must register optional content even when its runtime
     * dependency is absent, otherwise runData rewrites the generated resource
     * set without it and silently drops those files.
     */
    public static final boolean DATAGEN = net.neoforged.neoforge.data.loading.DatagenModLoader.isRunningDataGen();

    public static final CMIRegistrate REGISTRATE = CMIRegistrate.create(MODID);

    static {
        REGISTRATE.defaultCreativeTab(CMICreativeModeTabs.MAIN_TAB.getKey());
        REGISTRATE.setTooltipModifierFactory(CreateManaIndustry::createTooltipModifier);
    }

    private static TooltipModifier createTooltipModifier(Item item) {
        TooltipModifier description = new ItemDescription.Modifier(item, FontHelper.Palette.STANDARD_CREATE);
        if (item instanceof BlockItem blockItem && blockItem.getBlock() instanceof KineticManaGeneratorBlock) {
            return description.andThen(new KineticManaGeneratorTooltipModifier(
                    KineticManaGeneratorBlockEntity.MIN_STRESS_PER_RPM,
                    KineticManaGeneratorBlockEntity.MAX_STRESS_PER_RPM));
        }
        return description.andThen(TooltipModifier.mapNull(KineticStats.create(item)));
    }

    public CreateManaIndustry(IEventBus modEventBus, ModContainer modContainer) {
        TRICKSTER_ACTIVE = OptionalModVersions.active(OptionalModVersions.TRICKSTER);
        BNB_ACTIVE = OptionalModVersions.active(OptionalModVersions.BITS_AND_BOBS) && TRICKSTER_ACTIVE;
        HEX_ACTIVE = OptionalModVersions.active(OptionalModVersions.HEXCASTING);
        ARS_ACTIVE = OptionalModVersions.active(OptionalModVersions.ARS_NOUVEAU);
        IRIS_ACTIVE = OptionalModVersions.active(OptionalModVersions.IRIS);
        SABLE_ACTIVE = OptionalModVersions.active(OptionalModVersions.SABLE);
        SODIUM_ACTIVE = OptionalModVersions.active(OptionalModVersions.SODIUM);
        com.iridium126.createmanaindustry.infrastructure.loading.CMIConditions.register(modEventBus);

        REGISTRATE.registerEventListeners(modEventBus);
        com.iridium126.createmanaindustry.dimension.gen.markov.MarkovTreeFeature.register(modEventBus);
        com.iridium126.createmanaindustry.dimension.gen.AllvrChunkGenerator.register(modEventBus);
        modEventBus.addListener(CMICapabilities::register);
        modEventBus.addListener(CreateManaIndustry::registerPayloads);
        CMICreativeModeTabs.register(modEventBus);
        CMIRecipeTypes.register(modEventBus);
        CMIComponents.register(modEventBus);
        CMIAttachments.register(modEventBus);
        com.iridium126.createmanaindustry.infrastructure.advancement.CMIAdvancementTriggers.register(modEventBus);
        CMIBlocks.register();
        CMIFluids.register();
        CMIBlockEntityTypes.register();
        CMIItems.register();
        CMIPartialModels.register();
        CMISpriteShifts.register();
        modEventBus.addListener(CreateManaIndustry::registerDefaultsAfterRegistration);

        if (TRICKSTER_ACTIVE) {
            CMITricks.register();
        }
        if (HEX_ACTIVE) {
            CMIHexActions.register(modEventBus);
            NeoForge.EVENT_BUS.addListener(CMISlatePatternRecipes::onServerStarted);
            if (OptionalModVersions.active(OptionalModVersions.HEXPARSE)) {
                com.iridium126.createmanaindustry.compat.hexparse.HexParseCompat.register();
            }
        }
        if (HEX_ACTIVE && ModList.get().isLoaded("yes_steve_model")) {
            com.iridium126.createmanaindustry.compat.hexcasting.ysm.CMIYsmIotaTypes.register(modEventBus);
            com.iridium126.createmanaindustry.compat.hexcasting.ysm.CMIYsmActions.register(modEventBus);
            com.iridium126.createmanaindustry.compat.ysm.YsmServerRuntime.register();
            com.iridium126.createmanaindustry.compat.hexcasting.ysm.YsmInlineBootstrap.register();
        }
        if (HEX_ACTIVE && TRICKSTER_ACTIVE) {
            // Keep Inline and Trickster types out of this constructor's verifier.
            com.iridium126.createmanaindustry.compat.hextrick.bootstrap.HexTricksBootstrap.register(modEventBus);
        }

        // Allay dimension cube loading driver (block access is routed by the
        // allvr.* mixins; this only ticks the per-level cube map).
        NeoForge.EVENT_BUS.addListener(AllvrServerHandler::onLevelTick);
        NeoForge.EVENT_BUS.addListener(AllvrServerHandler::onChunkLoaded);
        NeoForge.EVENT_BUS.addListener(AllvrServerHandler::onEntityJoined);
        NeoForge.EVENT_BUS.addListener(AllvrServerHandler::onEntityEntered);
        NeoForge.EVENT_BUS.addListener(AllvrServerHandler::onChunkUnloaded);
        NeoForge.EVENT_BUS.addListener(AllvrServerHandler::onPlayerLoggedOut);
        NeoForge.EVENT_BUS.addListener(AllvrServerHandler::onPlayerChangedDimension);

        // Server-authoritative gameplay, stress and JIT config (synced to clients), and
        // the client-only rendering config. ServerConfig.build() must run after
        // block registration so the stress defaults are populated.
        ServerConfig.build();
        modContainer.registerConfig(ModConfig.Type.SERVER, ServerConfig.SPEC, ExperimentalStartup.SERVER_FILE);
        if (HEX_ACTIVE && ExperimentalStartup.settings().hexJitMode() != ServerConfig.HexJitMode.OFF) {
            com.iridium126.createmanaindustry.compat.hexcasting.jit.HexJitRuntime.register(modEventBus);
        }
        BlockStressValues.IMPACTS.registerProvider(ServerConfig::getImpact);
        BlockStressValues.CAPACITIES.registerProvider(ServerConfig::getCapacity);

        modContainer.registerConfig(ModConfig.Type.CLIENT, ClientConfig.SPEC, ExperimentalStartup.CLIENT_FILE);
    }

    public static ResourceLocation modLoc(String path) {
        return ResourceLocation.fromNamespaceAndPath(MODID, path);
    }

    private static void registerPayloads(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(MODID).versioned("42");
        com.iridium126.createmanaindustry.compat.hexcasting.network.ClientboundMindReturnedPacket.install(registrar);
        com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.register(registrar);
        registrar.playToClient(ClientboundStormRingPacket.TYPE,StormTraffic.measure(ClientboundStormRingPacket.STREAM_CODEC),ClientboundStormRingPacket::handle);
        registrar.playToClient(ClientboundStormBlastPacket.TYPE,StormTraffic.measure(ClientboundStormBlastPacket.STREAM_CODEC),ClientboundStormBlastPacket::handle);
        registrar.optional().playToClient(ClientboundStormBlastImpulsePacket.TYPE,
                StormTraffic.measure(ClientboundStormBlastImpulsePacket.STREAM_CODEC), ClientboundStormBlastImpulsePacket::handle);
        registrar.playToServer(ServerboundStormRingReadyPacket.TYPE,StormTraffic.measure(ServerboundStormRingReadyPacket.STREAM_CODEC),ServerboundStormRingReadyPacket::handle);
        registrar.versioned("36").playToClient(StormConstruction.TYPE, StormTraffic.measure(StormConstruction.CODEC), StormConstruction::handle);
        registrar.versioned("35").playToClient(StormCargo.TYPE, StormTraffic.measure(StormCargo.CODEC), StormCargo::handle);
        registrar.versioned("34").playToClient(StormGeodePackets.Frame.TYPE, StormTraffic.measure(StormGeodePackets.Frame.CODEC), StormGeodePackets.Frame::handle);
        registrar.versioned("34").playToServer(StormGeodePackets.Ready.TYPE, StormTraffic.measure(StormGeodePackets.Ready.CODEC), StormGeodePackets.Ready::handle);
        registrar.playToClient(com.iridium126.createmanaindustry.content.allaystorm.network.StormLodPacket.TYPE,StormTraffic.measure(com.iridium126.createmanaindustry.content.allaystorm.network.StormLodPacket.STREAM_CODEC),com.iridium126.createmanaindustry.content.allaystorm.network.StormLodPacket::handle);
        registrar.playToServer(com.iridium126.createmanaindustry.content.allaystorm.network.StormLodPreferencePacket.TYPE,StormTraffic.measure(com.iridium126.createmanaindustry.content.allaystorm.network.StormLodPreferencePacket.STREAM_CODEC),com.iridium126.createmanaindustry.content.allaystorm.network.StormLodPreferencePacket::handle);
        registrar.playToClient(com.iridium126.createmanaindustry.content.allaystorm.rift.AllaySkyPacket.TYPE,StormTraffic.measure(com.iridium126.createmanaindustry.content.allaystorm.rift.AllaySkyPacket.STREAM_CODEC),com.iridium126.createmanaindustry.content.allaystorm.rift.AllaySkyPacket::handle);
        registrar.playToClient(com.iridium126.createmanaindustry.content.allaystorm.rift.RiftSnapshotPacket.TYPE,StormTraffic.measure(com.iridium126.createmanaindustry.content.allaystorm.rift.RiftSnapshotPacket.STREAM_CODEC),com.iridium126.createmanaindustry.content.allaystorm.rift.RiftSnapshotPacket::handle);
        registrar.playToClient(com.iridium126.createmanaindustry.content.allaystorm.rift.RiftArrivalPacket.TYPE,StormTraffic.measure(com.iridium126.createmanaindustry.content.allaystorm.rift.RiftArrivalPacket.STREAM_CODEC),com.iridium126.createmanaindustry.content.allaystorm.rift.RiftArrivalPacket::handle);
        registrar.playToServer(com.iridium126.createmanaindustry.content.allaystorm.rift.RiftReadyPacket.TYPE,StormTraffic.measure(com.iridium126.createmanaindustry.content.allaystorm.rift.RiftReadyPacket.STREAM_CODEC),com.iridium126.createmanaindustry.content.allaystorm.rift.RiftReadyPacket::handle);
        registrar.playToClient(
                com.iridium126.createmanaindustry.compat.trickster.net.ClientboundSharedFatePacket.TYPE,
                com.iridium126.createmanaindustry.compat.trickster.net.ClientboundSharedFatePacket.STREAM_CODEC,
                com.iridium126.createmanaindustry.compat.trickster.net.ClientboundSharedFatePacket::handle);
        // Partition also synchronizes an arrow's embedded state through entity data.
        registrar.playToClient(
                com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionImpactPacket.TYPE,
                com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionImpactPacket.STREAM_CODEC,
                com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionImpactPacket::handle);
        registrar.playToClient(com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionPacket.TYPE,
                com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionPacket.STREAM_CODEC,
                com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionPacket::handle);
        registrar.playToClient(
                com.iridium126.createmanaindustry.compat.ysm.net.ClientboundYsmArchivePacket.TYPE,
                com.iridium126.createmanaindustry.compat.ysm.net.ClientboundYsmArchivePacket.STREAM_CODEC,
                com.iridium126.createmanaindustry.compat.ysm.net.ClientboundYsmArchivePacket::handle);
        registrar.playToClient(
                com.iridium126.createmanaindustry.compat.ysm.net.ClientboundYsmPreviewPacket.TYPE,
                com.iridium126.createmanaindustry.compat.ysm.net.ClientboundYsmPreviewPacket.STREAM_CODEC,
                com.iridium126.createmanaindustry.compat.ysm.net.ClientboundYsmPreviewPacket::handle);
        registrar.playToServer(
                com.iridium126.createmanaindustry.compat.ysm.net.ServerboundYsmPreviewRequestPacket.TYPE,
                com.iridium126.createmanaindustry.compat.ysm.net.ServerboundYsmPreviewRequestPacket.STREAM_CODEC,
                com.iridium126.createmanaindustry.compat.ysm.net.ServerboundYsmPreviewRequestPacket::handle);
        registrar.versioned("36").playToClient(
                ClientboundMistSyncPacket.TYPE,
                ClientboundMistSyncPacket.STREAM_CODEC,
                ClientboundMistSyncPacket::handle);
        // Tick-rate-aware authority requires matching clients; incompatible clients cannot lease records.
        PayloadRegistrar packageRegistrar=event.registrar("gpu-packages-15").optional();
        packageRegistrar.playToClient(com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundLightPackagePacket.TYPE,com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundLightPackagePacket.STREAM_CODEC,com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundLightPackagePacket::handle);
        packageRegistrar.playToServer(com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ServerboundLightPackageInteraction.TYPE,com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ServerboundLightPackageInteraction.STREAM_CODEC,com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ServerboundLightPackageInteraction::handle);
        packageRegistrar.playToServer(
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ServerboundPackagePacket.TYPE,
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ServerboundPackagePacket.STREAM_CODEC,
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ServerboundPackagePacket::handle);
        packageRegistrar.playToClient(
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundPackagePacket.TYPE,
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundPackagePacket.STREAM_CODEC,
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundPackagePacket::handle);
        packageRegistrar.playToClient(
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundPackageAckPacket.TYPE,
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundPackageAckPacket.STREAM_CODEC,
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundPackageAckPacket::handle);
        PayloadRegistrar observerRegistrar=event.registrar("gpu-package-observers-5").optional();
        observerRegistrar.playToServer(
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ServerboundPackageObserverPacket.TYPE,
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ServerboundPackageObserverPacket.STREAM_CODEC,
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ServerboundPackageObserverPacket::handle);
        observerRegistrar.playToClient(
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundPackageObserverPacket.TYPE,
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundPackageObserverPacket.STREAM_CODEC,
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundPackageObserverPacket::handle);
        PayloadRegistrar chainPackageRegistrar=event.registrar("gpu-chain-packages-2").optional();
        chainPackageRegistrar.playToServer(
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ServerboundChainPackagePacket.TYPE,
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ServerboundChainPackagePacket.STREAM_CODEC,
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ServerboundChainPackagePacket::handle);
        chainPackageRegistrar.playToClient(
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundChainPackagePacket.TYPE,
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundChainPackagePacket.STREAM_CODEC,
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundChainPackagePacket::handle);
        PayloadRegistrar chainInteractionRegistrar=event.registrar("gpu-chain-pickup-1").optional();
        chainInteractionRegistrar.playToServer(
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ServerboundChainInteractionPacket.TYPE,
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ServerboundChainInteractionPacket.STREAM_CODEC,
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ServerboundChainInteractionPacket::handle);
        chainInteractionRegistrar.playToClient(
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundChainInteractionPacket.TYPE,
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundChainInteractionPacket.STREAM_CODEC,
                com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundChainInteractionPacket::handle);
        // Allay Storm lifecycle/corrections, hits and authority position snapshots.
        registrar.playToClient(
                ClientboundStormStatePacket.TYPE,
                StormTraffic.measure(ClientboundStormStatePacket.STREAM_CODEC),
                ClientboundStormStatePacket::handle);
        registrar.playToClient(
                ClientboundStormDamagePacket.TYPE,
                StormTraffic.measure(ClientboundStormDamagePacket.STREAM_CODEC),
                ClientboundStormDamagePacket::handle);
        registrar.playToClient(
                ClientboundStormPositionsPacket.TYPE,
                StormTraffic.measure(ClientboundStormPositionsPacket.STREAM_CODEC),
                ClientboundStormPositionsPacket::handle);
        registrar.playToClient(
                ClientboundStormCenterPacket.TYPE,
                StormTraffic.measure(ClientboundStormCenterPacket.STREAM_CODEC),
                ClientboundStormCenterPacket::handle);
        registrar.playToServer(com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket.TYPE,
                StormTraffic.measure(com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket.STREAM_CODEC),
                com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket::handle);
        registrar.playBidirectional(
                com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket.TYPE,
                StormTraffic.measure(com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket.STREAM_CODEC),
                com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket::handle);
        // dive-wave AI: one event per wave launch/abort, contact self-reports
        registrar.playToClient(
                com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnPacket.TYPE,
                StormTraffic.measure(com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnPacket.STREAM_CODEC),
                com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnPacket::handle);
        registrar.playToClient(com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnSnapshotRequest.TYPE,
                StormTraffic.measure(com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnSnapshotRequest.STREAM_CODEC),
                com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnSnapshotRequest::handle);
        registrar.playBidirectional(
                com.iridium126.createmanaindustry.content.allaystorm.network.StormOuterPacket.TYPE,
                StormTraffic.measure(com.iridium126.createmanaindustry.content.allaystorm.network.StormOuterPacket.STREAM_CODEC),
                com.iridium126.createmanaindustry.content.allaystorm.network.StormOuterPacket::handle);
        registrar.playBidirectional(com.iridium126.createmanaindustry.content.allaystorm.network.StormColumnSnapshotPacket.TYPE,
                StormTraffic.measure(com.iridium126.createmanaindustry.content.allaystorm.network.StormColumnSnapshotPacket.STREAM_CODEC),
                com.iridium126.createmanaindustry.content.allaystorm.network.StormColumnSnapshotPacket::handle);
        registrar.playToClient(
                ClientboundStormWavePacket.TYPE,
                StormTraffic.measure(ClientboundStormWavePacket.STREAM_CODEC),
                ClientboundStormWavePacket::handle);
        registrar.playToClient(StormWaveUpdate.TYPE, StormTraffic.measure(StormWaveUpdate.CODEC), StormWaveUpdate::handle);
        registrar.playToServer(
                ServerboundStormHitPacket.TYPE,
                StormTraffic.measure(ServerboundStormHitPacket.STREAM_CODEC),
                ServerboundStormHitPacket::handle);
        registrar.playToServer(
                ServerboundStormWaveContactPacket.TYPE,
                StormTraffic.measure(ServerboundStormWaveContactPacket.STREAM_CODEC),
                ServerboundStormWaveContactPacket::handle);
        registrar.playToServer(
                ServerboundStormPositionsPacket.TYPE,
                StormTraffic.measure(ServerboundStormPositionsPacket.STREAM_CODEC),
                ServerboundStormPositionsPacket::handle);
        registrar.playToServer(
            com.iridium126.createmanaindustry.dimension.net.ServerboundAllvrResyncPacket.TYPE,
            com.iridium126.createmanaindustry.dimension.net.ServerboundAllvrResyncPacket.STREAM_CODEC,
            com.iridium126.createmanaindustry.dimension.net.ServerboundAllvrResyncPacket::handle);
        // Allay dimension cube streaming: block data + block entities; the
        // client-side vanilla light engine derives light from block states.
        registrar.playToClient(
                ClientboundAllvrCubePacket.TYPE,
                ClientboundAllvrCubePacket.STREAM_CODEC,
                ClientboundAllvrCubePacket::handle);
        registrar.playToClient(
                ClientboundAllvrForgetCubePacket.TYPE,
                ClientboundAllvrForgetCubePacket.STREAM_CODEC,
                ClientboundAllvrForgetCubePacket::handle);
        registrar.playToClient(
                ClientboundAllvrBlockUpdatePacket.TYPE,
                ClientboundAllvrBlockUpdatePacket.STREAM_CODEC,
                ClientboundAllvrBlockUpdatePacket::handle);
    }

    /**
     * Registers runtime defaults that reference this mod's registered objects,
     * mirroring Create's own {@code registerDefaults} pattern: they must run after
     * registration has finished (hence {@code FMLCommonSetupEvent} + enqueueWork),
     * not in the constructor where entries are still unbound.
     */
    private static void registerDefaultsAfterRegistration(FMLCommonSetupEvent event) {
        if (SABLE_ACTIVE)
            event.enqueueWork(com.iridium126.createmanaindustry.content.allaystorm.StormGeodeSable::installIfPresent);
        event.enqueueWork(() -> {
            // Allay Burner provides seething-equivalent boiler heat while ALLAYHEATED.
            // The custom BoilerHeater reads the Allay Burner's own HEAT_LEVEL (it has
            // no BlazeBurnerBlock.HEAT_LEVEL, so Create's BLAZE_BURNER heater cannot be
            // reused) and takes priority over the passive boiler-heaters tag provider.
            BoilerHeater.REGISTRY.register(CMIBlocks.ALLAY_BURNER.get(),
                (level, pos, state) -> state.getValue(AllayBurnerBlock.HEAT_LEVEL)
                        == AllayBurnerBlock.HeatLevel.ALLAYHEATED ? 2 : BoilerHeater.NO_HEAT);
        });
    }

}
