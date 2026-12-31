package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.content.allaystorm.GeodeFragmentEntity;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import java.util.ArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.level.LevelEvent;

/** The block model writes scene depth once. Only its swept heat source enters the smoke solver. */
@EventBusSubscriber(modid = CreateManaIndustry.MODID, value = Dist.CLIENT)
public final class GeodeFragmentRenderer extends EntityRenderer<GeodeFragmentEntity> {
    private final BlockRenderDispatcher blocks;
    private static final ArrayList<Track> TRACKS = new ArrayList<>();

    public static void register(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(GeodeFragmentEntity.TYPE.get(), GeodeFragmentRenderer::new);
    }

    private GeodeFragmentRenderer(EntityRendererProvider.Context context) {
        super(context);
        blocks = context.getBlockRenderDispatcher();
        shadowRadius = .32f;
    }

    @Override public ResourceLocation getTextureLocation(GeodeFragmentEntity entity) {
        return TextureAtlas.LOCATION_BLOCKS;
    }

    @Override public void render(GeodeFragmentEntity entity, float yaw, float partial, PoseStack pose,
                                 MultiBufferSource buffers, int light) {
        float age = entity.age(partial);
        if (age < 0) return;
        int seed = entity.getUUID().hashCode();
        pose.pushPose();
        pose.translate(0, entity.getBbHeight() * .5, 0);
        pose.mulPose(Axis.YP.rotation((seed & 31) + age * (3 + (seed & 7))));
        pose.mulPose(Axis.XP.rotation(age * (4 + ((seed >>> 8) & 7))));
        pose.scale(.91f, .91f, .91f);
        pose.translate(-.5, -.5, -.5);
        int glow = entity.cold() ? 0 : Math.clamp((int) (24 - age * 17), 0, 15);
        int packed = LightTexture.pack(Math.max(glow, LightTexture.block(light)), LightTexture.sky(light));
        blocks.renderSingleBlock(entity.rock(), pose, buffers, packed, OverlayTexture.NO_OVERLAY);
        pose.popPose();
    }

    private static final class Track {
        final GeodeFragmentEntity entity;
        Vec3 previous;
        long lastFeed = -100;
        boolean quenched;
        Track(GeodeFragmentEntity entity) { this.entity = entity; }
    }

    @SubscribeEvent public static void join(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide && event.getEntity() instanceof GeodeFragmentEntity e)
            TRACKS.add(new Track(e));
    }
    @SubscribeEvent public static void leave(EntityLeaveLevelEvent event) {
        if (event.getLevel().isClientSide && event.getEntity() instanceof GeodeFragmentEntity e)
            TRACKS.removeIf(t -> t.entity == e);
    }
    @SubscribeEvent public static void unload(LevelEvent.Unload event) {
        if (event.getLevel().isClientSide()) TRACKS.removeIf(t -> t.entity.level() == event.getLevel());
    }

    static void collect(GeodeImpactState state, float partial) {
        state.trailCount = 0;
        if (state.bodyId == null || state.fragmentCount() == 0) return;
        for (int i = 0; i < TRACKS.size(); i++) {
            Track t = TRACKS.get(i);
            var e = t.entity;
            if (e.isRemoved() || e.cold() || !state.bodyId.equals(e.body())) continue;
            float age = e.age(partial);
            if (age < 0 || age > 1.85f) continue;
            Vec3 p = e.getPosition(partial).add(0, e.getBbHeight() * .5, 0);
            if (!state.sim.bounds.contains(p)) { t.previous = null; continue; }
            Vec3 last = t.previous == null || p.distanceToSqr(t.previous) > 16 ? p : t.previous;
            int mineral = e.rock().is(Blocks.SMOOTH_BASALT) ? 1 : e.rock().is(Blocks.CALCITE) ? 2 : 3;
            state.trail(last, p, age, mineral);
            t.previous = p;
            t.lastFeed = e.level().getGameTime();
        }
    }

    /** A few render-only embers outside the moving volume. No extra 3D grids per fragment. */
    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        var mc = Minecraft.getInstance();
        if (mc.level == null || mc.isPaused() || !ClientConfig.stormGeodeImpactEnabled) return;
        for (int i = 0; i < TRACKS.size(); i++) {
            Track t = TRACKS.get(i);
            var e = t.entity;
            if (e.level() != mc.level || e.isRemoved() || e.age(0) < .05f) continue;
            if (e.cold()) {
                if (!t.quenched) mc.level.addParticle(ParticleTypes.CLOUD, e.getX(), e.getY(), e.getZ(), 0, .09, 0);
                t.quenched = true;
            } else if (e.age(0) < 2 && mc.level.getGameTime() - t.lastFeed > 2) {
                mc.level.addParticle(e.age(0) < .8f && e.tickCount % 2 == 0 ? ParticleTypes.FLAME : ParticleTypes.SMOKE,
                        e.getX(), e.getY() + .4, e.getZ(), 0, .025, 0);
            }
        }
    }
}
