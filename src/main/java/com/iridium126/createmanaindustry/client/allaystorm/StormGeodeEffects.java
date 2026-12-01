package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuPrograms;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderResources;
import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import com.iridium126.createmanaindustry.client.gpu.state.GpuTexture2DState;
import com.iridium126.createmanaindustry.client.render.shaderpack.WorldEffectState;
import com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.lwjgl.opengl.*;
import org.lwjgl.system.MemoryStack;

/** Client-only ballistic meshes, glow, and fluid feedback seeded by the impact event. */
public final class StormGeodeEffects {
    private static final int MAX_EFFECTS = 64;
    private static final DustParticleOptions GOLD = new DustParticleOptions(new Vector3f(1, .66f, .2f), .78f);
    private static final DustParticleOptions BLUE = new DustParticleOptions(new Vector3f(.18f, .73f, 1), 1.05f);
    private static final ArrayDeque<Burst> bursts = new ArrayDeque<>();
    private static final ArrayDeque<Trail> trails = new ArrayDeque<>();
    private static ClientLevel level;
    private static int program, vao, lastTrailTick;
    private static boolean failed;
    private static StormGeodePackMesh packMesh;
    private static long packFrame = -1;
    private static boolean packFailed;

    private record Burst(Vec3 center, float power, int seed, long tick, boolean wet) {}
    private static final class Trail {
        final UUID body;
        Vec3 previous;
        final long start;
        Trail(UUID body, Vec3 point, long start) {
            this.body = body;
            this.previous = point;
            this.start = start;
        }
    }

    private StormGeodeEffects() {}

    static void accept(StormGeodePackets.Frame frame) {
        syncWorld();
        if (level == null || Minecraft.getInstance().player == null
                || Minecraft.getInstance().player.distanceToSqr(frame.center()) > 224 * 224) return;
        long tick = level.getGameTime();
        if (frame.phase() == StormGeodePackets.LAUNCH) {
            if (frame.body() != null) limit(trails, new Trail(frame.body(), frame.center(), tick));
            level.playLocalSound(frame.center().x, frame.center().y, frame.center().z, SoundEvents.AMETHYST_BLOCK_CHIME,
                    SoundSource.HOSTILE, 3f, .65f, true);
            return;
        }
        impact(frame.center(), frame.power(), frame.id());
    }

    /**
     * The single impact-burst entry point: debris, fluid feedback and both sounds. A real IMPACT frame
     * and {@code /cmi particle emit storm_geode_impact} call this, so a preview is the real effect.
     */
    public static boolean impact(Vec3 point, float power, int seed) {
        syncWorld();
        if (level == null) return false;
        long tick = level.getGameTime();
        BlockPos water = waterAt(point);
        limit(bursts, new Burst(point, power, seed, tick, water != null));
        level.playLocalSound(point.x, point.y, point.z, SoundEvents.AMETHYST_CLUSTER_BREAK, SoundSource.BLOCKS, 4, .58f, true);
        for (int i = 0; i < 30; i++) {
            double angle = i * 2.39996323;
            double speed = .09 + .23 * level.random.nextFloat();
            var type = water == null ? i % 3 == 0 ? ParticleTypes.FLASH : ParticleTypes.CLOUD : ParticleTypes.BUBBLE_COLUMN_UP;
            level.addParticle(type, point.x + Math.sin(angle) * 1.2, point.y + 1, point.z + Math.cos(angle) * 1.2,
                    Math.cos(angle) * speed, .17 + level.random.nextFloat() * .32, Math.sin(angle) * speed);
        }
        if (water != null) {
            int surface = water.getY();
            while (surface < level.getMaxBuildHeight() - 1 && surface < water.getY() + 96
                    && level.getFluidState(water.atY(surface)).is(FluidTags.WATER)) surface++;
            if (!level.getFluidState(water.atY(surface)).is(FluidTags.WATER)) for (int i = 0; i < 32; i++) {
                double angle = i * 2.39996323;
                level.addParticle(ParticleTypes.SPLASH, water.getX() + .5 + Math.cos(angle) * 2,
                        surface + .1, water.getZ() + .5 + Math.sin(angle) * 2, 0, .6, 0);
            }
        }
        return true;
    }

    private static BlockPos waterAt(Vec3 point) {
        var p = BlockPos.containing(point);
        for (int y = 0; y <= 3; y++) if (level.getFluidState(p.above(y)).is(FluidTags.WATER)) return p.above(y);
        return null;
    }

    private static <T> void limit(ArrayDeque<T> list, T value) {
        if (list.size() == MAX_EFFECTS) list.removeFirst();
        list.addLast(value);
    }

    private static void syncWorld() {
        var current = Minecraft.getInstance().level;
        if (level != current) {
            level = current;
            bursts.clear();
            trails.clear();
            lastTrailTick = Integer.MIN_VALUE;
        }
    }

    public static void render(RenderLevelStageEvent event) {
        syncWorld();
        if (level == null || bursts.isEmpty() && trails.isEmpty()) return;
        long tick = level.getGameTime();
        float partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        trails(tick, partial);
        bursts.removeIf(effect -> tick - effect.tick >= 64);
        if (bursts.isEmpty() || failed) return;
        try (var state = new WorldEffectState(); var texture = new GpuTexture2DState(0);
             var stack = MemoryStack.stackPush()) {
            if (program == 0) initialize();
            Vec3 camera = event.getCamera().getPosition();
            var matrix = new Matrix4f(event.getProjectionMatrix()).mul(event.getModelViewMatrix());
            GpuBindings.program(program);
            GL30.glBindVertexArray(vao);
            GL20.glUniformMatrix4fv(location("uViewProjection"), false, matrix.get(stack.mallocFloat(16)));
            GL20.glUniform1i(location("uAtlas"), 0);
            var mc = Minecraft.getInstance();
            GpuTexture2DState.bind(0, mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getId());
            GL33.glBindSampler(0, 0);
            sprite("uBasalt", Blocks.SMOOTH_BASALT);
            sprite("uCalcite", Blocks.CALCITE);
            sprite("uAmethyst", Blocks.AMETHYST_BLOCK);
            RenderSystem.enableDepthTest();
            RenderSystem.disableCull();
            RenderSystem.disableBlend();
            RenderSystem.depthMask(true);
            if (packFrame != com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.renderFrameToken())
                for (Burst burst : bursts) draw(burst, camera, tick, partial, false);
            RenderSystem.enableBlend();
            RenderSystem.blendFunc(GL11.GL_ONE, GL11.GL_ONE);
            RenderSystem.depthMask(false);
            for (Burst burst : bursts) draw(burst, camera, tick, partial, true);
        } catch (RuntimeException failure) {
            reload();
            failed = true;
            CreateManaIndustry.LOGGER.warn("Unable to render storm geode fragments", failure);
        }
    }

    public static void packSolid(RenderLevelStageEvent event) {
        syncWorld();
        if (level == null || bursts.isEmpty() || packFailed || !CreateManaIndustry.IRIS_ACTIVE
                || !com.iridium126.createmanaindustry.infrastructure.config.ClientConfig.shaderPackIntegration
                || !com.iridium126.createmanaindustry.client.render.shaderpack.IrisWorldEffects.shaderPackActive()) return;
        long tick = level.getGameTime();
        float partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        Vec3 camera = event.getCamera().getPosition();
        try (var state = new WorldEffectState(); var textures = new GpuTexture2DState(0, 1, 2)) {
            if (packMesh == null) {
                var source = GpuShaderResources.loader("createmanaindustry", "shaders/particles/");
                packMesh = new StormGeodePackMesh(source.apply("storm_geode_debris.vsh"));
            }
            var view = new Matrix4f(event.getModelViewMatrix());
            var projection = new Matrix4f(event.getProjectionMatrix());
            IrisEntities.draw(() -> {
                int capture = packMesh.captureProgram;
                for (Burst burst : bursts) {
                    float age = Math.max(0, (tick - burst.tick + partial) / 20f);
                    double distance = burst.center.distanceToSqr(camera);
                    if (distance > 192 * 192 || age >= 3.15f) continue;
                    int lod = distance <= 64 * 64 ? 1 : distance <= 112 * 112 ? 2 : 4;
                    GpuBindings.program(capture);
                    inputs(capture, burst, camera, age);
                    sprite(capture, "uBasalt", Blocks.SMOOTH_BASALT);
                    sprite(capture, "uCalcite", Blocks.CALCITE);
                    sprite(capture, "uAmethyst", Blocks.AMETHYST_BLOCK);
                    int light = net.minecraft.client.renderer.LevelRenderer.getLightColor(level,
                            BlockPos.containing(burst.center.add(0, 1, 0)));
                    packMesh.draw(view, projection, light, lod);
                }
            });
            packFrame = com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.renderFrameToken();
        } catch (RuntimeException | LinkageError failure) {
            packFailed = true;
            CreateManaIndustry.LOGGER.warn("Storm geode pack material unavailable, using the depth-tested local material", failure);
        }
    }

    private static final class IrisEntities {
        static void draw(Runnable work) {
            var pipeline = net.irisshaders.iris.Iris.getPipelineManager().getPipelineNullable();
            if (pipeline == null || net.irisshaders.iris.shadows.ShadowRenderingState.areShadowsCurrentlyBeingRendered()) return;
            var previous = pipeline.getPhase();
            pipeline.setPhase(net.irisshaders.iris.pipeline.WorldRenderingPhase.ENTITIES);
            try {
                work.run();
            } finally {
                pipeline.setPhase(previous);
            }
        }
    }

    public static void shadows(Vec3 camera, Matrix4fc modelView, Matrix4fc projection) {
        syncWorld();
        if (level == null || bursts.isEmpty() || failed) return;
        float partial = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false);
        long tick = level.getGameTime();
        try (var state = new WorldEffectState(); var texture = new GpuTexture2DState(0);
             var stack = MemoryStack.stackPush()) {
            if (program == 0) initialize();
            GpuBindings.program(program);
            GL30.glBindVertexArray(vao);
            var matrix = new Matrix4f(projection).mul(modelView);
            GL20.glUniformMatrix4fv(location("uViewProjection"), false, matrix.get(stack.mallocFloat(16)));
            var atlas = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
            GpuTexture2DState.bind(0, atlas.getId());
            GL33.glBindSampler(0, 0);
            GL20.glUniform1i(location("uAtlas"), 0);
            RenderSystem.enableDepthTest();
            RenderSystem.disableCull();
            RenderSystem.disableBlend();
            RenderSystem.depthMask(true);
            RenderSystem.colorMask(false, false, false, false);
            for (Burst burst : bursts) {
                if (burst.center.distanceToSqr(camera) > 96 * 96 || tick - burst.tick > 62) continue;
                inputs(burst, camera, Math.max(0, (tick - burst.tick + partial) / 20f));
                mesh(0, 24, 24);
            }
        } catch (RuntimeException failure) {
            CreateManaIndustry.LOGGER.debug("Storm geode shadow pass unavailable", failure);
        }
    }

    private static void trails(long tick, float partial) {
        if (lastTrailTick == (int) tick) return;
        lastTrailTick = (int) tick;
        for (Iterator<Trail> iterator = trails.iterator(); iterator.hasNext();) {
            var trail = iterator.next();
            if (tick - trail.start > 38) {
                iterator.remove();
                continue;
            }
            Vec3 at = StormGeodeClient.bodyCenter(trail.body, partial);
            if (at == null) continue;
            Vec3 travel = at.subtract(trail.previous);
            if (travel.lengthSqr() > 256) {
                trail.previous = at;
                continue;
            }
            for (int i = 0; i < 16; i++) {
                double angle = i * 2.39996323 + tick * .41;
                Vec3 p = trail.previous.lerp(at, i / 16d).add(Math.cos(angle) * 1.25, Math.sin(angle) * 1.25, 0);
                level.addParticle(i % 3 == 0 ? GOLD : BLUE, p.x, p.y, p.z, -.1 * travel.x, 0, -.1 * travel.z);
            }
            trail.previous = at;
        }
    }

    private static void draw(Burst burst, Vec3 camera, long tick, float partial, boolean glow) {
        double distance = burst.center.distanceToSqr(camera);
        if (distance > 192 * 192) return;
        int lod = distance <= 64 * 64 ? 1 : distance <= 112 * 112 ? 2 : 4;
        float age = Math.max(0, (tick - burst.tick + partial) / 20f);
        inputs(burst, camera, age);
        if (!glow) {
            mesh(0, 24, 256 / lod);
            mesh(1, 72, 128 / lod);
        } else {
            mesh(2, 72, 128 / lod);
            if (age < 1.05f) {
                mesh(3, 576, 1);
                mesh(4, 576, 1);
            }
        }
    }

    private static void inputs(Burst burst, Vec3 camera, float age) {
        inputs(program, burst, camera, age);
    }

    private static void inputs(int target, Burst burst, Vec3 camera, float age) {
        Vec3 p = burst.center.subtract(camera);
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.setFloatUniform(target, "uOrigin", (float) p.x, (float) p.y, (float) p.z);
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.setFloatUniform(target, "uPower", burst.power);
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.setFloatUniform(target, "uAge", age);
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.setUIntUniform(target, "uSeed", burst.seed);
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.setIntUniform(target, "uWet", burst.wet ? 1 : 0);
    }

    private static void mesh(int mode, int vertices, int instances) {
        GL20.glUniform1i(location("uMode"), mode);
        GL31.glDrawArraysInstanced(GL11.GL_TRIANGLES, 0, vertices, instances);
    }

    private static int location(String name) {
        return com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.loc(program, name);
    }

    private static void sprite(String uniform, Block block) {
        sprite(program, uniform, block);
    }

    private static void sprite(int target, String uniform, Block block) {
        var sprite = Minecraft.getInstance().getBlockRenderer().getBlockModelShaper().getParticleIcon(block.defaultBlockState());
        int location = com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.loc(target, uniform);
        GL41.glProgramUniform4f(target, location, sprite.getU0(), sprite.getV0(), sprite.getU1(), sprite.getV1());
    }

    private static void initialize() {
        var source = GpuShaderResources.loader("createmanaindustry", "shaders/particles/");
        program = GpuShaderCompiler.graphics("storm geode fragments", source.apply("storm_geode_debris.vsh"),
                source.apply("storm_geode_debris.fsh"));
        vao = GL30.glGenVertexArrays();
    }

    public static void reload() {
        if (packMesh != null) packMesh.close();
        packMesh = null;
        packFrame = -1;
        packFailed = false;
        GpuPrograms.delete(program);
        if (vao != 0) GL30.glDeleteVertexArrays(vao);
        program = 0;
        vao = 0;
        failed = false;
    }
}

