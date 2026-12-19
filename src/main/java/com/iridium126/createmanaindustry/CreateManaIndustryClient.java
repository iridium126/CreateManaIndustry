package com.iridium126.createmanaindustry;

import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormRingPacket;
import com.iridium126.createmanaindustry.client.particles.engine.AllayFeatherGpu;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormBlastImpulsePacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormBlastPacket;
import com.iridium126.createmanaindustry.client.allaystorm.StormCollisionRuntime;

import com.iridium126.createmanaindustry.client.particles.BlockParticleEmitterClient;
import com.iridium126.createmanaindustry.client.packages.feedback.PackageLightClient;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import com.iridium126.createmanaindustry.infrastructure.config.ExperimentalStartup;
import com.iridium126.createmanaindustry.client.render.mist.MistClientHandler;
import com.iridium126.createmanaindustry.client.render.InlineTrickRenderer;
import com.iridium126.createmanaindustry.client.render.InlineYsmGeometryRenderer;
import com.iridium126.createmanaindustry.client.ponder.CMIPonderPlugin;
import com.iridium126.createmanaindustry.client.allaystorm.AllayStormClientHandler;
import com.iridium126.createmanaindustry.client.render.YsmClientPreviews;
import com.iridium126.createmanaindustry.compat.ysm.client.YsmClientArchives;
import com.iridium126.createmanaindustry.compat.ysm.net.ClientboundYsmArchivePacket;
import com.iridium126.createmanaindustry.compat.ysm.net.ClientboundYsmPreviewPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormCenterPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormDamagePacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormPositionsPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormStatePacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket;
import com.iridium126.createmanaindustry.content.fluids.mist.network.ClientboundMistSyncPacket;
import com.iridium126.createmanaindustry.dimension.net.ClientboundAllvrBlockUpdatePacket;
import com.iridium126.createmanaindustry.dimension.net.ClientboundAllvrCubePacket;
import com.iridium126.createmanaindustry.dimension.net.ClientboundAllvrForgetCubePacket;
import com.samsthenerd.inline.api.client.InlineClientAPI;

import net.createmod.catnip.levelWrappers.WrappedClientLevel;
import net.createmod.ponder.foundation.PonderIndex;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.level.FoliageColor;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import com.iridium126.createmanaindustry.client.config.ClientConfigScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import com.iridium126.createmanaindustry.infrastructure.output.CMILog;

// This class will not load on dedicated servers. Accessing client side code from here is safe.
@Mod(value = CreateManaIndustry.MODID, dist = Dist.CLIENT)
@EventBusSubscriber(modid = CreateManaIndustry.MODID, value = Dist.CLIENT)
public class CreateManaIndustryClient {
    public CreateManaIndustryClient(ModContainer container) {
        container.registerExtensionPoint(IConfigScreenFactory.class, ClientConfigScreen::create);

        // Common payload handlers expose typed installation points instead of
        // linking client-only implementations into classes loaded on servers.
        com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.installClient(
                com.iridium126.createmanaindustry.client.particles.engine.ParticleRuntime.INSTANCE::requestStormInteraction,
                com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE::interactionMotion,
                com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE::interactionStatus);
        com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.installRitualClient(
                com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE::stageRitual);
        ClientboundStormStatePacket.installClientHandler(AllayStormClientHandler::onState);
        com.iridium126.createmanaindustry.content.allaystorm.rift.RiftSnapshotPacket.install(com.iridium126.createmanaindustry.client.allaystorm.rift.AllaySkyProvider::snapshot);
        com.iridium126.createmanaindustry.content.allaystorm.rift.AllaySkyPacket.install(com.iridium126.createmanaindustry.client.allaystorm.rift.AllaySkyProvider::context);
        com.iridium126.createmanaindustry.content.allaystorm.rift.RiftArrivalPacket.install(com.iridium126.createmanaindustry.client.allaystorm.rift.RiftArrivalClient::receive);
        com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundPackagePacket.installClientHandler(
                com.iridium126.createmanaindustry.client.packages.authority.PackageAuthorityClient::receive);
        com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundPackageAckPacket.installClientHandler(
                com.iridium126.createmanaindustry.client.packages.authority.PackageAuthorityClient::receiveAcks);
        com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundPackageObserverPacket.installClientHandler(
                com.iridium126.createmanaindustry.client.packages.feedback.PackageLightObserverClient::receive);
        com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundLightPackagePacket.installClientHandler(com.iridium126.createmanaindustry.client.packages.feedback.PackageLightClient::receive);
        com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundChainPackagePacket.installClientHandler(
                com.iridium126.createmanaindustry.client.packages.authority.PackageAuthorityClient::receiveChain);
        com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundChainInteractionPacket.installClientHandler(
                com.iridium126.createmanaindustry.client.packages.world.PackageWorldRuntime::chainInteraction);
        if (ExperimentalStartup.settings().clientPackages()) {
            com.iridium126.createmanaindustry.content.logistics.gpupackage.PackageChainClientHooks.install(
                    com.iridium126.createmanaindustry.client.packages.authority.PackageChainClientOwnership.INSTANCE);
            com.iridium126.createmanaindustry.content.logistics.gpupackage.PackageForceHooks.install(
                    com.iridium126.createmanaindustry.client.packages.world.PackageForceClient.HOOKS);
        }
        ClientboundStormDamagePacket.installClientHandler(AllayStormClientHandler::onDamage);
        ClientboundStormPositionsPacket.installClientHandler(AllayStormClientHandler::onPositions);
        com.iridium126.createmanaindustry.compat.hexcasting.network.ClientboundMindReturnedPacket.installClientHandler(packet -> {
            var level = net.minecraft.client.Minecraft.getInstance().level;
            if (level != null && level.getEntity(packet.entityId()) instanceof net.minecraft.world.entity.Mob mob)
                mob.getPersistentData().remove(
                        com.iridium126.createmanaindustry.compat.hexcasting.network.ClientboundMindReturnedPacket.BRAINSWEPT_TAG);
        });
        ClientboundStormCenterPacket.installClientHandler(AllayStormClientHandler::onCenter);
        com.iridium126.createmanaindustry.client.allaystorm.lod.StormLodClient.install();
        com.iridium126.createmanaindustry.content.allaystorm.network.StormOuterPacket.installClientHandler(com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE::outer);
        ClientboundStormRingPacket.installClientHandler(com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE::applyRings);
        ClientboundStormBlastPacket.installClientHandler(StormCollisionRuntime::acceptBlast);
        ClientboundStormBlastImpulsePacket.installClientHandler(AllayFeatherGpu.INSTANCE::acceptBlast);
        if (CreateManaIndustry.SABLE_ACTIVE)
        com.iridium126.createmanaindustry.content.allaystorm.StormCargo.install(
                com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.INSTANCE::cargo);
        com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.Link.install(
                com.iridium126.createmanaindustry.client.allaystorm.StormChainRenderer::accept);
        com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.install(
                com.iridium126.createmanaindustry.client.allaystorm.StormGeodeClient.INSTANCE::accept);
        com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket.installClientHandler(com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE::completeAttack);
        ClientboundStormWavePacket.installClientHandler(AllayStormClientHandler::onWave);
        com.iridium126.createmanaindustry.content.allaystorm.network.StormWaveUpdate.install(
                com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE::applyWaveUpdate);
        com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnSnapshotRequest.installClientHandler(com.iridium126.createmanaindustry.client.allaystorm.ColumnSnapshotClient.INSTANCE::request);
        com.iridium126.createmanaindustry.content.allaystorm.network.StormColumnSnapshotPacket.installClientHandler(com.iridium126.createmanaindustry.client.allaystorm.ColumnSnapshotClient.INSTANCE::receive);
        com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnPacket.installClientHandler(
                com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE::applyColumn);
        ClientboundAllvrCubePacket.installClientHandler(
                com.iridium126.createmanaindustry.client.dimension.AllvrClientCubeCache::queueCube);
        ClientboundAllvrBlockUpdatePacket.installClientHandler(
                com.iridium126.createmanaindustry.client.dimension.AllvrClientCubeCache::applyBlockUpdate);
        ClientboundAllvrForgetCubePacket.installClientHandler(
                packet -> com.iridium126.createmanaindustry.client.dimension.AllvrClientCubeCache
                        .forgetCube(packet.cubePos(), packet.generation()));
        if (net.neoforged.fml.ModList.get().isLoaded("yes_steve_model")) {
            ClientboundYsmPreviewPacket.installClientHandler(YsmClientPreviews::accept);
            ClientboundYsmArchivePacket.installClientHandler(YsmClientArchives::accept);
        }

        // Bridge the client cube cache into the common-side collision mixin —
        // the common bytecode must not reference client classes (dedicated
        // servers never load them), so the resolver is injected here instead.
        com.iridium126.createmanaindustry.dimension.AllvrClientBlockHook.setResolver(
            com.iridium126.createmanaindustry.client.dimension.AllvrClientCubeCache::getBlockState);
        // LevelReader#hasChunkAt(int, int) has no Y parameter, but the client
        // uses it as the movement gate for LocalPlayer#tick. An unloaded
        // Allay cube is a valid void-air area, so it must not make the client
        // skip movement simulation and position packets while the server is
        // asynchronously loading the cube after the player enters it.
        com.iridium126.createmanaindustry.dimension.AllvrClientBlockHook.setChunkResolver(
            (x, z) -> {
                Minecraft mc = Minecraft.getInstance();
                if (mc.level == null || mc.player == null
                    || mc.level.dimension() != com.iridium126.createmanaindustry.dimension.AllvrDimensions.ALLAY_LEVEL) {
                    return null;
                }
                int y = mc.player.blockPosition().getY();
                if (com.iridium126.createmanaindustry.dimension.AllvrDimensionLimits.isVanillaY(y)) {
                    return null;
                }
                return Boolean.TRUE;
            });

        ClientboundMistSyncPacket.installClientHandler(packet -> {
            var level = net.minecraft.client.Minecraft.getInstance().level;
            if (level != null && level.dimension().location().equals(packet.dimension()))
                MistClientHandler.setActive(packet.pos(), packet.fluid(), packet.radius(), packet.owner());
        });
        MistClientHandler.init();
        com.iridium126.createmanaindustry.client.render.geodeimpact.GeodeImpactIrisHook.init();
        com.iridium126.createmanaindustry.client.allaystorm.visual.StormVisualProbe.init();

        if (CreateManaIndustry.HEX_ACTIVE && CreateManaIndustry.TRICKSTER_ACTIVE)
            com.iridium126.createmanaindustry.client.greattrick.GreatTrickClient.register();
        if (CreateManaIndustry.HEX_ACTIVE && CreateManaIndustry.TRICKSTER_ACTIVE)
            com.iridium126.createmanaindustry.client.greattrick.SharedFateClient.install();
            com.iridium126.createmanaindustry.client.greattrick.PartitionClient.install();
        if (CreateManaIndustry.HEX_ACTIVE && CreateManaIndustry.TRICKSTER_ACTIVE)
            InlineClientAPI.INSTANCE.addRenderer(InlineTrickRenderer.INSTANCE);
        if (CreateManaIndustry.HEX_ACTIVE && net.neoforged.fml.ModList.get().isLoaded("yes_steve_model"))
            InlineClientAPI.INSTANCE.addRenderer(InlineYsmGeometryRenderer.INSTANCE);
    }

    /**
     * GPU particle frame hooks. Iris prepares before shadows when integration
     * is active; AFTER_SKY reuses that commit or performs the normal preparation.
     * The entity merge consumes it mid-renderLevel. AFTER_LEVEL submits the
     * remaining draws and closes timing for the same main-camera scope.
     */
    @SubscribeEvent
    private static void onRenderLevelStage(RenderLevelStageEvent event) {
        // NB: Stage is a plain class of constants (not an enum) in this NeoForge
        // version, so stage dispatch must use identity comparison, not switch.
        var stage = event.getStage();
        if(stage==RenderLevelStageEvent.Stage.AFTER_ENTITIES)
            com.iridium126.createmanaindustry.client.packages.feedback.PackageLightClient.render(event);
        if(stage==RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES)
            com.iridium126.createmanaindustry.client.allaystorm.StormChainRenderer.render(event);
        if(stage==RenderLevelStageEvent.Stage.AFTER_PARTICLES)
            com.iridium126.createmanaindustry.client.allaystorm.StormGeodeEffects.render(event);
        // ALLVR terrain is rendered by Sodium's normal terrain pass.  There is
        // deliberately no second ALLVR terrain draw here; Iris therefore sees
        // the same pass/framebuffer/material path as ordinary Sodium sections.
        if (stage == RenderLevelStageEvent.Stage.AFTER_SKY) {
            if(CreateManaIndustry.HEX_ACTIVE)com.iridium126.createmanaindustry.client.hex.pattern.HexPatternService.prepareWorld();
            com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.beginFrame(event.getCamera(),
                    event.getModelViewMatrix(), event.getProjectionMatrix(), event.getPartialTick());
            com.iridium126.createmanaindustry.client.render.geodeimpact.GeodeImpactRuntime.INSTANCE.captureCamera(event);
        } else if (stage == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            var scene = com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE;
            scene.endFrame(event.getCamera(), event.getModelViewMatrix(), event.getProjectionMatrix());
            if(CreateManaIndustry.HEX_ACTIVE)com.iridium126.createmanaindustry.client.hex.pattern.HexPatternService.drawWorld();
            com.iridium126.createmanaindustry.client.render.geodeimpact.GeodeImpactRuntime.INSTANCE.render(event);
            scene.drawThrusterPlumes(event);
        }
    }

    @SubscribeEvent
    private static void onChainTick(ClientTickEvent.Pre event) {
        com.iridium126.createmanaindustry.client.allaystorm.StormChainRenderer.tick();
    }

    /**
     * Cube block-entity ticking on the client (Create's rotation/mixer
     * animations are client-BE driven; the server half runs from
     * {@code AllvrCubeMap#tick}). Vanilla also ticks BEs client-side, so this
     * mirrors it for cubes, which sit outside the vanilla BE tick loop.
     */
    @SubscribeEvent
    private static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if(mc.level!=null&&!mc.isPaused()&&mc.level.tickRateManager().runsNormally())
            com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE.captureNativeTick(mc.level.getGameTime(),mc.player);
        BlockParticleEmitterClient.tick(mc);
        if (mc.level != null
            && mc.level.dimension() == com.iridium126.createmanaindustry.dimension.AllvrDimensions.ALLAY_LEVEL) {
            // Publish packet decodes prepared off-thread. The handoff is
            // drained completely; there is no client-thread quota here.
            com.iridium126.createmanaindustry.client.dimension.AllvrClientCubeCache.tick();
            com.iridium126.createmanaindustry.client.dimension.AllvrClientCubeCache.tickBlockEntities();
            // Voxy is the client-side LOD owner.  Cube arrivals are ingested
            // through Voxy's native section pipeline; there is no Allay LOD
            // request/response protocol or server-side LOD state anymore.
            com.iridium126.createmanaindustry.client.dimension.lod.voxy.AllvrVoxyClientIngest.tick();
        }
        if (CreateManaIndustry.SODIUM_ACTIVE)
            com.iridium126.createmanaindustry.client.dimension.render.sodium.AllvrSodiumBridge.tick();
    }

    /** Releases the GPU particle engine's resources when the game shuts down. */
    @SubscribeEvent
    private static void onGameShuttingDown(GameShuttingDownEvent event) {
        com.iridium126.createmanaindustry.client.render.geodeimpact.GeodeImpactRuntime.INSTANCE.reload();
        com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.close();
    }

    /**
     * Melee attack against MODEL (allay) particles: when the engine's
     * per-frame GPU hit query says an allay is under the crosshair (and the
     * CPU block-occlusion check agrees), the vanilla handling is cancelled and
     * replaced with a fully local synthetic attack ({@code
     * ModelInteractionRuntime.handlePlayerAttack}) -- cooldown scaling, crits,
     * enchantments and knockback all mirror {@code Player.attack}, but no
     * interact packet is sent. A miss falls through to the vanilla miss swing.
     */
    @SubscribeEvent
    private static void onAttackKey(InputEvent.InteractionKeyMappingTriggered event) {
        if (!event.isAttack()) return;
        if (!ClientConfig.packageGpuAuthority && PackageLightClient.input(true)) {
            event.setCanceled(true);
            event.setSwingHand(false);
        } else if (com.iridium126.createmanaindustry.client.particles.interaction.ModelInteractionRuntime.INSTANCE.handlePlayerAttack()) {
            event.setCanceled(true);
        }
    }

    /**
     * Use-key fall-through for the synthetic crosshair pick: {@code
     * ModelInteractionRuntime.injectCrosshairPick} surfaces an ENTITY hit on the
     * client-side proxy ({@code proxyFor}), and vanilla {@code startUseItem}
     * would run the proxy's {@code Allay.mobInteract} as client-side
     * prediction — handing the held item to a throwaway object (count
     * desyncs, ITEM_GIVEN plays, the server never sees an entity). The storm
     * allay is not an entity: the click is cancelled and replayed against
     * the pre-injection vanilla pick result ({@code
     * ModelInteractionRuntime.replayVanillaUse}) exactly as if the particle weren't
     * there — items stay in hand, real entities and blocks behind the allay
     * respond normally. Real allay entities never match this gate (plain
     * engine object identity, and vanilla picking always outranks the
     * injected proxy when one is nearer).
     */
    @SubscribeEvent
    private static void onUseKey(InputEvent.InteractionKeyMappingTriggered event) {
        if (!event.isUseItem())
            return;
        if (!ClientConfig.packageGpuAuthority && PackageLightClient.input(false)) {
            event.setCanceled(true);
            event.setSwingHand(false);
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (!(mc.hitResult instanceof EntityHitResult hit)
                || !com.iridium126.createmanaindustry.client.particles.interaction.ModelInteractionRuntime.INSTANCE.isSyntheticPickTarget(hit.getEntity()))
            return;
        event.setCanceled(true);
        event.setSwingHand(false);
        var interaction = com.iridium126.createmanaindustry.client.particles.interaction.ModelInteractionRuntime.INSTANCE;
        if (!interaction.captureStormAllay(mc)) interaction.replayVanillaUse(mc);
    }

    @SubscribeEvent
    private static void onClientSetup(FMLClientSetupEvent event) {
        var sodium = com.iridium126.createmanaindustry.client.dimension.render.sodium.AllvrSodiumCompatibilityProbe.probe();
        if (sodium.available()) {
            CreateManaIndustry.LOGGER.info(CMILog.ALLVR + "Sodium native terrain bridge enabled: adapter Sodium_0813_1211 ({})",
                sodium.reason());
        } else {
            // Optional dependency: without a supported Sodium build the Allay
            // terrain bridge stays off, exactly like an install without Sodium.
            CreateManaIndustry.LOGGER.info(CMILog.ALLVR + "Sodium terrain bridge inactive: {}", sodium.reason());
        }
        event.enqueueWork(() -> {
            try {
                com.iridium126.createmanaindustry.client.particles.engine.spatial.ParticleNativeModules.prepareOptix();
            } catch (java.io.IOException | RuntimeException | LinkageError failure) {
                CreateManaIndustry.LOGGER.warn(CMILog.PARTICLES + "RT native preparation unavailable: {}",failure.toString());
            }
            PonderIndex.addPlugin(new CMIPonderPlugin());

            // Render Coolant through the translucent pass like Minecraft water.
            // Registered here (not via FluidBuilder.renderType) because
            // CMIFluids loads on dedicated servers, where a RenderType lambda
            // would trip the RuntimeDistCleaner. Both variants are covered.
            ItemBlockRenderTypes.setRenderLayer(CMIFluids.COOLANT.get(), RenderType.translucent());
            ItemBlockRenderTypes.setRenderLayer(CMIFluids.COOLANT.getSource(), RenderType.translucent());
        });
    }

    /** Tints the glowing vine with the biome's foliage color. */
    @SubscribeEvent
    private static void onRegisterBlockColors(RegisterColorHandlersEvent.Block event) {
		event.register((state, level, pos, tintIndex) -> level != null && pos != null
			? BiomeColors.getAverageFoliageColor(level, pos)
			: FoliageColor.getDefaultColor(), CMIBlocks.GLOWING_VINE.get());
	}

	/** Mirrors vanilla ItemColors.createDefault's foliage tint for vine items. */
	@SubscribeEvent
	private static void onRegisterItemColors(RegisterColorHandlersEvent.Item event) {
		event.register((stack, tintIndex) -> FoliageColor.getDefaultColor(), CMIBlocks.GLOWING_VINE.get());
	}

    /**
     * Clears client mist sources and GPU particles when the
     * client's level/dimension changes.
     */
    @SubscribeEvent
    private static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof net.minecraft.client.multiplayer.ClientLevel) com.iridium126.createmanaindustry.client.allaystorm.rift.AllaySkyProvider.clear();
        if (event.getLevel() instanceof net.minecraft.client.multiplayer.ClientLevel) com.iridium126.createmanaindustry.client.allaystorm.rift.RiftArrivalClient.clear();
        // In single-player the integrated server posts Unload for its ServerLevels
        // on the same bus — only react to the CLIENT's own level so a server
        // dimension unload (e.g. the nether timing out) doesn't clear the
        // overworld's effects. Both handlers key their sources by BlockPos only
        // (no dimension), so without a clear on dimension switch they'd linger at
        // the same absolute coordinates in the new dimension.
        if (event.getLevel() instanceof net.minecraft.client.multiplayer.ClientLevel clientLevel) {
            if (CreateManaIndustry.SABLE_ACTIVE) {
                com.iridium126.createmanaindustry.client.render.amethystthruster.AmethystThrusterWorldIndex.unload(clientLevel);
            }
            com.iridium126.createmanaindustry.client.render.geodeimpact.GeodeImpactRuntime.INSTANCE.unload(clientLevel);
            BlockParticleEmitterClient.clear();
            MistClientHandler.clearAll();
            // Allay-dimension streamed cubes die with the level (dimension
            // switch or logout); the server restarts the stream on re-entry.
            com.iridium126.createmanaindustry.client.dimension.AllvrClientCubeCache.clear();
            // Voxy owns persistent LOD state; only transient Allay ingest
            // queues are cleared when the client level goes away.
            com.iridium126.createmanaindustry.client.dimension.lod.voxy.AllvrVoxyClientIngest.clear();
            // and the Sodium-side section registrations with them
            if (CreateManaIndustry.SODIUM_ACTIVE)
                com.iridium126.createmanaindustry.client.dimension.render.sodium.AllvrSodiumBridge.clear();
            // The reset must be SYNCHRONOUS here (NeoForge posts Unload inside
            // setLevel, BEFORE the dimension loading screen): the old queued
            // clear() was only drained at the new level's first compute frame,
            // so a new-dimension storm ACTIVATE applied on the loading screen
            // in between was wiped right after (the server never re-sends an
            // ACTIVATE until the player re-enters the activation range).
            com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.onLevelChanged();
        }
    }

    /**
     * Clears GPU particles on world join as well (the engine pool is world
     * anchored; entering a new world must not keep the previous one's particles).
     * Synchronous for the same reason as {@link #onLevelUnload}.
     */
    @SubscribeEvent
    private static void onLevelLoad(LevelEvent.Load event) {
        // Ponder constructs a temporary ClientLevel when its scene first spawns a particle.
        if (!(event.getLevel() instanceof ClientLevel) || event.getLevel() instanceof WrappedClientLevel) return;
        BlockParticleEmitterClient.clear();
        com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.onLevelChanged();
        // Terrain binds in AllvrMinecraftLevelMixin after the old world's
        // Unload; this constructor-time Load is too early for that state.
    }
    @SubscribeEvent
    private static void onAllvrNativeChunkLoaded(net.neoforged.neoforge.event.level.ChunkEvent.Load event) {
        if (event.getLevel() == com.iridium126.createmanaindustry.client.dimension.AllvrClientCubeCache.currentLevel()) {
            var engine = com.iridium126.createmanaindustry.client.dimension.AllvrClientCubeCache.lightEngine();
            if (engine != null) engine.onNativeColumnChanged(event.getChunk().getPos().x, event.getChunk().getPos().z);
        }
    }

    @SubscribeEvent
    private static void onAllvrNativeChunkUnloaded(net.neoforged.neoforge.event.level.ChunkEvent.Unload event) {
        if (event.getLevel() == com.iridium126.createmanaindustry.client.dimension.AllvrClientCubeCache.currentLevel()) {
            var engine = com.iridium126.createmanaindustry.client.dimension.AllvrClientCubeCache.lightEngine();
            if (engine != null) engine.onNativeColumnUnloaded(event.getChunk().getPos().x, event.getChunk().getPos().z);
        }
    }

}
