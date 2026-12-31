package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.allaystorm.StormCollisionRuntime;
import com.iridium126.createmanaindustry.client.allaystorm.StormGeodeVoxels;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleSpace;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderResources;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms;
import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames;
import org.joml.Matrix4fc;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.*;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.function.Function;

/** Owns the geode solver, shared flow and noise fields, and volume rendering programs. */
final class GeodeImpactGpu implements AutoCloseable {
    private static final int GAS_G = GL30.GL_RGBA16F, PRS_F = GL30.GL_RGBA32F, MASK = GL30.GL_R8UI;
    private final Function<String, String> shaders;
    private final int[] programs = new int[25];
    private final java.util.Map<Integer, GeodeImpactSim.Scratch> scratch = new java.util.HashMap<>();
    private static final int ADVECT_GAS = 0, SOURCES = 1, ADVECT_VEL = 2, VEL_SOURCES = 3, CURL = 4, CONFINE = 5,
            DIVERGENCE = 6, JACOBI = 7, PROJECT = 8, LIGHT_NEAR = 9, LIGHT_FAR = 10, KEY = 11, MARCH = 12,
            TEMPORAL = 13, COLLISION = 14, SPARKS_SIM = 15, SPARKS_DRAW = 16, COMBINE = 17,
            LAUNCH_GAS = 18, LAUNCH_VEL = 19, LAUNCH_MARCH = 20, LAUNCH_DISTANCE = 21,
            TRANSFER = 22, SHARDS = 23, TILES = 24;
    private int flow, noise, depthSampler;
    private int vao, sparkFramebuffer;

    GeodeImpactGpu() {
        this(GpuShaderResources.loader(CreateManaIndustry.MODID, "shaders/geodeimpact/"),
                GpuShaderResources.loader(CreateManaIndustry.MODID, "shaders/particles/"));
    }

    GeodeImpactGpu(Function<String, String> shaders, Function<String, String> chunks) {
        this.shaders = shaders;
        try {
            programs[ADVECT_GAS] = GpuShaderCompiler.compute("geode impact advect gas", shaders.apply("sim_advect_gas.comp"));
            programs[SOURCES] = GpuShaderCompiler.compute("geode impact sources", shaders.apply("sim_sources.comp"));
            programs[ADVECT_VEL] = GpuShaderCompiler.compute("geode impact advect vel", shaders.apply("sim_advect_vel.comp"));
            programs[VEL_SOURCES] = GpuShaderCompiler.compute("geode impact vel sources", shaders.apply("sim_vel_sources.comp"));
            programs[CURL] = GpuShaderCompiler.compute("geode impact curl", shaders.apply("sim_curl.comp"));
            programs[CONFINE] = GpuShaderCompiler.compute("geode impact confine", shaders.apply("sim_confine.comp"));
            programs[DIVERGENCE] = GpuShaderCompiler.compute("geode impact divergence", shaders.apply("sim_divergence.comp"));
            programs[JACOBI] = GpuShaderCompiler.compute("geode impact jacobi", shaders.apply("sim_jacobi.comp"));
            programs[PROJECT] = GpuShaderCompiler.compute("geode impact project", shaders.apply("sim_project.comp"));
            programs[LIGHT_NEAR] = GpuShaderCompiler.compute("geode impact light near", shaders.apply("sim_light_near.comp"));
            programs[LIGHT_FAR] = GpuShaderCompiler.compute("geode impact light far", shaders.apply("sim_light_far.comp"));
            programs[KEY] = GpuShaderCompiler.compute("geode impact key", shaders.apply("sim_key.comp"));
            programs[MARCH] = GpuShaderCompiler.compute("geode impact march", shaders.apply("march.comp"));
            programs[TEMPORAL] = GpuShaderCompiler.compute("geode impact temporal", shaders.apply("temporal.comp"));
            programs[TRANSFER] = GpuShaderCompiler.compute("geode field transfer", shaders.apply("impact_transfer.comp"));
            programs[SHARDS] = GpuShaderCompiler.compute("geode fragments", shaders.apply("impact_fragments.comp"));
            programs[TILES] = GpuShaderCompiler.compute("geode occupancy", shaders.apply("impact_tiles.comp"));
            programs[COMBINE] = GpuShaderCompiler.compute("geode impact combine", shaders.apply("combine.comp"));
            String collision = "#version 450 core\n"
                    + "#define CMI_RESOURCE_SAMPLER_STORM_MOVING " + GpuResourceConstants.SAMPLER_STORM_MOVING + "\n"
                    + "#define CMI_RESOURCE_STORM_MOVING_WORDS " + GpuResourceConstants.STORM_MOVING_WORDS + "u\n"
                    + chunks.apply("chunks/storm_collision.glsl") + "\n"
                    + shaders.apply("collision_raster.comp") + "\n";
            programs[COLLISION] = GpuShaderCompiler.compute("geode impact collision", collision);
            programs[SPARKS_SIM] = GpuShaderCompiler.compute("geode impact sparks sim", shaders.apply("sparks_sim.comp"));
            programs[SPARKS_DRAW] = GpuShaderCompiler.graphics("geode impact sparks",
                    shaders.apply("sparks.vsh"), shaders.apply("sparks.fsh"));
            vao = GL45.glCreateVertexArrays();
            sparkFramebuffer = GL45.glCreateFramebuffers();
            prepareUpload();
            flow = bakeFlow();
            noise = bakeNoise();
        } catch (RuntimeException | LinkageError failure) {
            close();
            throw failure;
        }
    }

    private void ensureLaunchPrograms() {
        if (programs[LAUNCH_MARCH] != 0) return;
        programs[LAUNCH_DISTANCE] = GpuShaderCompiler.compute("geode launch voxel distance", shaders.apply("launch_distance.comp"));
        programs[LAUNCH_GAS] = GpuShaderCompiler.compute("geode launch gas", shaders.apply("launch_sources.comp"));
        programs[LAUNCH_VEL] = GpuShaderCompiler.compute("geode launch velocity", shaders.apply("launch_velocity.comp"));
        programs[LAUNCH_MARCH] = GpuShaderCompiler.compute("geode launch march", shaders.apply("launch_march.comp"));
    }

    static int texture3D(int size, int cross, int internal, int format, int type, boolean linear) {
        int texture = storage3D(size, cross, cross, internal, linear);
        GL44.glClearTexImage(texture, 0, format, type, (ByteBuffer) null);
        return texture;
    }

    private static void prepareUpload() {
        GpuBindings.bind(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
        GL11.glPixelStorei(GL12.GL_UNPACK_IMAGE_HEIGHT, 0);
        GL11.glPixelStorei(GL12.GL_UNPACK_SKIP_IMAGES, 0);
    }

    private static int storage3D(int size, int height, int depth, int internal, boolean linear) {
        int texture = GL45.glCreateTextures(GL12.GL_TEXTURE_3D);
        GL45.glTextureStorage3D(texture, 1, internal, size, height, depth);
        checkStorage(texture, size);
        GL45.glTextureParameteri(texture, GL11.GL_TEXTURE_MIN_FILTER, linear ? GL11.GL_LINEAR : GL11.GL_NEAREST);
        GL45.glTextureParameteri(texture, GL11.GL_TEXTURE_MAG_FILTER, linear ? GL11.GL_LINEAR : GL11.GL_NEAREST);
        GL45.glTextureParameteri(texture, GL12.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL45.glTextureParameteri(texture, GL12.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL45.glTextureParameteri(texture, GL12.GL_TEXTURE_WRAP_R, GL12.GL_CLAMP_TO_EDGE);
        return texture;
    }

    static int texture2D(int w, int h, boolean linear) {
        int texture = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
        GL45.glTextureStorage2D(texture, 1, GAS_G, w, h);
        checkStorage(texture, w);
        GL45.glTextureParameteri(texture, GL11.GL_TEXTURE_MIN_FILTER, linear ? GL11.GL_LINEAR : GL11.GL_NEAREST);
        GL45.glTextureParameteri(texture, GL11.GL_TEXTURE_MAG_FILTER, linear ? GL11.GL_LINEAR : GL11.GL_NEAREST);
        GL45.glTextureParameteri(texture, GL12.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL45.glTextureParameteri(texture, GL12.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        // Empty radiance with full transmittance: an unprepared layer leaves the scene untouched.
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var clear = stack.mallocFloat(4);
            clear.put(0f).put(0f).put(0f).put(1f).flip();
            GL44.glClearTexImage(texture, 0, GL11.GL_RGBA, GL11.GL_FLOAT, clear);
        }
        return texture;
    }

    private static void checkStorage(int texture, int width) {
        if (texture != 0 && GL45.glGetTextureLevelParameteri(texture, 0, GL11.GL_TEXTURE_WIDTH) == width) return;
        GpuObjectNames.deleteTexture(texture);
        throw new IllegalStateException("GPU could not allocate a geode texture of width " + width);
    }

    private static int repeat3D(int size, ByteBuffer data) {
        int texture = GL45.glCreateTextures(GL12.GL_TEXTURE_3D);
        GL45.glTextureStorage3D(texture, 1, GL11.GL_RGBA8, size, size, size);
        GL45.glTextureSubImage3D(texture, 0, 0, 0, 0, size, size, size, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, data);
        GL45.glTextureParameteri(texture, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL45.glTextureParameteri(texture, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL45.glTextureParameteri(texture, GL12.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
        GL45.glTextureParameteri(texture, GL12.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
        GL45.glTextureParameteri(texture, GL12.GL_TEXTURE_WRAP_R, GL11.GL_REPEAT);
        return texture;
    }

    /** Divergence-free sum of random waves; the swirl never compresses the gas. */
    private static int bakeFlow() {
        int size = 48, modes = 64;
        long seed = 777;
        int[] kx = new int[modes], ky = new int[modes], kz = new int[modes];
        double[] ax = new double[modes], ay = new double[modes], az = new double[modes], ph = new double[modes];
        int found = 0;
        while (found < modes) {
            seed = (seed * 1664525L + 1013904223L) & 0xffffffffL;
            double rx = ((seed >>> 8) & 0xffffff) / 16777216.0;
            seed = (seed * 1664525L + 1013904223L) & 0xffffffffL;
            double ry = ((seed >>> 8) & 0xffffff) / 16777216.0;
            seed = (seed * 1664525L + 1013904223L) & 0xffffffffL;
            double rz = ((seed >>> 8) & 0xffffff) / 16777216.0;
            int ix = (int) Math.round(rx * 20 - 10), iy = (int) Math.round(ry * 20 - 10), iz = (int) Math.round(rz * 20 - 10);
            double len = Math.sqrt(ix * ix + iy * iy + iz * iz);
            if (len < 2 || len > 10) continue;
            seed = (seed * 1664525L + 1013904223L) & 0xffffffffL;
            double v0 = ((seed >>> 8) & 0xffffff) / 16777216.0 - 0.5;
            seed = (seed * 1664525L + 1013904223L) & 0xffffffffL;
            double v1 = ((seed >>> 8) & 0xffffff) / 16777216.0 - 0.5;
            seed = (seed * 1664525L + 1013904223L) & 0xffffffffL;
            double v2 = ((seed >>> 8) & 0xffffff) / 16777216.0 - 0.5;
            double cx = iy * v2 - iz * v1, cy = iz * v0 - ix * v2, cz = ix * v1 - iy * v0;
            double norm = Math.sqrt(cx * cx + cy * cy + cz * cz);
            if (norm < 1e-9) continue;
            double gain = Math.pow(len, -5.0 / 6.0) / norm;
            kx[found] = ix; ky[found] = iy; kz[found] = iz;
            ax[found] = cx * gain; ay[found] = cy * gain; az[found] = cz * gain;
            seed = (seed * 1664525L + 1013904223L) & 0xffffffffL;
            ph[found] = ((seed >>> 8) & 0xffffff) / 16777216.0 * Math.PI * 2;
            found++;
        }
        // Integer wave numbers have only size distinct phases per mode.
        double[] wave = new double[modes * size];
        for (int i = 0; i < modes; i++) for (int j = 0; j < size; j++)
            wave[i * size + j] = Math.cos(j * (Math.PI * 2 / size) + ph[i]);
        float[] field = new float[size * size * size * 3];
        double peak = 0;
        int at = 0;
        for (int z = 0; z < size; z++) for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) {
            double vx = 0, vy = 0, vz = 0;
            for (int i = 0; i < modes; i++) {
                double c = wave[i * size + Math.floorMod(kx[i] * x + ky[i] * y + kz[i] * z, size)];
                vx += ax[i] * c; vy += ay[i] * c; vz += az[i] * c;
            }
            field[at++] = (float) vx; field[at++] = (float) vy; field[at++] = (float) vz;
            peak = Math.max(peak, Math.max(Math.abs(vx), Math.max(Math.abs(vy), Math.abs(vz))));
        }
        ByteBuffer data = BufferUtils.createByteBuffer(size * size * size * 4);
        for (int i = 0; i < size * size * size; i++) {
            for (int c = 0; c < 3; c++) data.put((byte) Math.round((field[i * 3 + c] / peak * 127.5 + 127.5)));
            data.put((byte) 255);
        }
        data.flip();
        return repeat3D(size, data);
    }

    private static int bakeNoise() {
        int size = 32;
        byte[] data = new byte[size * size * size * 4];
        long seed = 12345;
        for (int i = 0; i < data.length; i++) {
            seed = (seed * 1664525L + 1013904223L) & 0xffffffffL;
            data[i] = (byte) (seed >>> 24);
        }
        ByteBuffer buffer = BufferUtils.createByteBuffer(data.length);
        buffer.put(data).flip();
        return repeat3D(size, buffer);
    }

    private int rawDepthSampler() {
        if (depthSampler == 0) {
            depthSampler = GL33.glGenSamplers();
            GL33.glSamplerParameteri(depthSampler, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL33.glSamplerParameteri(depthSampler, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL33.glSamplerParameteri(depthSampler, GL14.GL_TEXTURE_COMPARE_MODE, GL11.GL_NONE);
        }
        return depthSampler;
    }

    private static void bindTex(int unit, int target, int texture) {
        GpuBindings.texture(unit, target, texture);
        GL33.glBindSampler(unit, 0);
    }

    private static void bindImage(int unit, int texture, int access, int format) {
        GpuBindings.image(unit, texture, 0, true, 0, access, format);
    }

    private static void bindScreenImage(int unit, int texture, int access) {
        GpuBindings.image(unit, texture, 0, false, 0, access, GAS_G);
    }

    private static void barrier() {
        GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42.GL_TEXTURE_FETCH_BARRIER_BIT
                | GL43.GL_SHADER_STORAGE_BARRIER_BIT);
    }

    private void dispatch(int program, GeodeImpactSim sim, int size) {
        GpuBindings.program(program);
        int side = (sim.crossSection(size) + 3) / 4;
        GL43.glDispatchCompute((size + 3) / 4, side, side);
        barrier();
    }

    private void dispatch2D(int program, int x, int y) {
        GpuBindings.program(program);
        GL43.glDispatchCompute((x + 7) / 8, (y + 7) / 8, 1);
        barrier();
    }

    private static void f3(int program, String name, double x, double y, double z) {
        GpuUniforms.setFloatUniform(program, name, (float) x, (float) y, (float) z);
    }

    private static void grid(int program, String name, GeodeImpactSim sim, int size) {
        int side = sim.crossSection(size);
        GpuUniforms.uniform3i(program, GpuUniforms.loc(program, name), size, side, side);
    }

    private static void lookUniforms(int program, GeodeImpactLook look) {
        float s = look.scale();
        GpuUniforms.uniform4f(program, GpuUniforms.loc(program, "uShape"), look.fireRadius() / s,
                look.flameHeight() / s, look.smokeHeight() / s, look.dustRadius() / s);
        GpuUniforms.setFloatUniform(program, "uStrength", look.strength());
        GpuUniforms.setFloatUniform(program, "uPeak", GeodeImpactLook.PEAK);
    }

    private static void common(int program, GeodeVolume state) {
        var sim = state.sim;
        var p = sim.preset;
        double scale = state instanceof GeodeImpactState impact ? impact.look.scale() : 1;
        f3(program, "uOrigin", 0, 0, 0);
        f3(program, "uBox", sim.bounds.getXsize() / scale, sim.bounds.getYsize() / scale, sim.bounds.getZsize() / scale);
        grid(program, "uGrid", sim, p.gas());
        grid(program, "uVelGrid", sim, p.velocity());
        grid(program, "uLightGrid", sim, p.nearLight());
        grid(program, "uFarGrid", sim, p.farLight());
        GpuUniforms.setFloatUniform(program, "uDt", (float) state.stepSeconds());
        GpuUniforms.setFloatUniform(program, "uTime", (float) state.simTime);
        GpuUniforms.setUIntUniform(program, "uSeed", state.seed);
        f3(program, "uBlast", (sim.blastX - sim.originX) / scale, (sim.blastY - sim.originY) / scale, (sim.blastZ - sim.originZ) / scale);
        GpuUniforms.setIntUniform(program, "uFlight", sim.flight ? 1 : 0);
        GpuUniforms.setIntUniform(program, "uBreaking", !sim.flight && state.simTime <= .55 && sim.rock != 0 ? 1 : 0);
        if (state instanceof GeodeLaunch launch) {
            float wind = Math.clamp(launch.speed / launch.scale, 13f, 25f);
            // Limit excitation at high speeds before the T^4 term erases the mineral spectrum.
            float drive = launch.emitting() ? .55f + .54f * launch.speed / (24f + launch.speed) : 0f;
            GpuUniforms.uniform4f(program, GpuUniforms.loc(program, "uWind"), wind, drive, launch.turnY, launch.turnZ);
            var spin = launch.spin;
            f3(program, "uSpin", spin.x, spin.y, spin.z);
            plotUniforms(program, launch.plotRotation, launch.pivot, launch.pitch, 1);
            GpuUniforms.setFloatUniform(program, "uSamples", launch.sim.samplesPerBlock);
        } else if (state instanceof GeodeImpactState impact) {
            var body = impact.body;
            var o = body.offset();
            var v = body.velocity();
            var spin = body.omega();
            GpuUniforms.uniform4f(program, GpuUniforms.loc(program, "uBody"),
                    (float) (o.x / scale), (float) (o.y / scale), (float) (o.z / scale), body.radius() / (float) scale);
            f3(program, "uIncoming", v.x / scale, v.y / scale, v.z / scale);
            f3(program, "uSpin", spin.x, spin.y, spin.z);
            plotUniforms(program, body.worldToPlot(), body.pivot(), body.pitch(), scale);
            GpuUniforms.setIntUniform(program, "uShardCount", impact.fragmentCount());
            GpuUniforms.setIntUniform(program, "uStage", impact.stage);
            GpuUniforms.setFloatUniform(program, "uScale", impact.look.scale());
            GpuUniforms.setFloatUniform(program, "uDissipate", impact.dissipating ? 1f : 0f);
            GpuUniforms.setIntUniform(program, "uSteam", impact.mode == GeodeImpactMode.STEAM ? 1 : 0);
        }
    }

    private static void plotUniforms(int program, Matrix3f m, Vec3 pivot, Vec3 pitch, double scale) {
        int x = GpuUniforms.loc(program, "uPlotX");
        if (x < 0) return;
        GpuUniforms.uniform4f(program, x, m.m00(), m.m10(), m.m20(), (float) pivot.x);
        GpuUniforms.uniform4f(program, GpuUniforms.loc(program, "uPlotY"), m.m01(), m.m11(), m.m21(), (float) pivot.y);
        GpuUniforms.uniform4f(program, GpuUniforms.loc(program, "uPlotZ"), m.m02(), m.m12(), m.m22(), (float) pivot.z);
        f3(program, "uPitch", pitch.x / scale, pitch.y / scale, pitch.z / scale);
    }

    private static int uploadCells(StormGeodeVoxels grid) {
        int texture = storage3D(grid.width, grid.height, grid.depth, MASK, false);
        prepareUpload();
        var bytes = MemoryUtil.memAlloc(grid.width * grid.height * grid.depth);
        try {
            grid.write(bytes);
            GL45.glTextureSubImage3D(texture, 0, 0, 0, 0, grid.width, grid.height, grid.depth,
                    GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_BYTE, bytes);
        } finally {
            MemoryUtil.memFree(bytes);
        }
        return texture;
    }

    /** A separable distance transform in plot space is reusable through every rigid pose. */
    private void uploadPlot(GeodeLaunch launch) {
        var sim = launch.sim;
        var grid = launch.voxels;
        var pitch = launch.pitch;
        if (sim.uploadedPlot == grid && sim.uploadedPitch.equals(pitch)) return;
        GpuObjectNames.deleteTexture(sim.mask);
        GpuObjectNames.deleteTexture(sim.surfaceDistance);
        sim.mask = sim.surfaceDistance = 0;
        sim.mask = uploadCells(grid);
        int n = Math.clamp(36 / Math.max(grid.width, Math.max(grid.height, grid.depth)), 1, 4);
        // Half-texel centres land exactly on block boundaries. Include room for the detached bow.
        int pad = Math.min(32, 1 + (int) Math.ceil(1.65 * n / Math.min(pitch.x, Math.min(pitch.y, pitch.z))));
        int x = grid.width * n + 2 * pad + 1, y = grid.height * n + 2 * pad + 1, z = grid.depth * n + 2 * pad + 1;
        sim.surfaceDistance = storage3D(x, y, z, GL30.GL_R16F, true);
        int scratch = storage3D(x, y, grid.depth, GL30.GL_R16F, false);
        try {
            int program = programs[LAUNCH_DISTANCE];
            GpuBindings.program(program);
            bindTex(11, GL12.GL_TEXTURE_3D, sim.mask);
            f3(program, "uPitch", pitch.x, pitch.y, pitch.z);
            GpuUniforms.setFloatUniform(program, "uSamples", n);
            GpuUniforms.setIntUniform(program, "uPad", pad);
            for (int axis = 0; axis < 3; axis++) {
                GpuUniforms.setIntUniform(program, "uAxis", axis);
                int src = axis == 1 ? sim.surfaceDistance : scratch;
                int dst = axis == 1 ? scratch : sim.surfaceDistance;
                bindImage(0, src, GL42.GL_READ_ONLY, GL30.GL_R16F);
                bindImage(1, dst, GL42.GL_WRITE_ONLY, GL30.GL_R16F);
                int ny = axis == 0 ? grid.height : y, nz = axis < 2 ? grid.depth : z;
                GL43.glDispatchCompute((x + 3) / 4, (ny + 3) / 4, (nz + 3) / 4);
                barrier();
            }
        } finally {
            GpuObjectNames.deleteTexture(scratch);
        }
        sim.uploadedPlot = grid;
        sim.uploadedPitch = pitch;
        sim.samplesPerBlock = n;
        sim.historyValid = false;
    }

    private void fields(GeodeImpactSim sim) {
        bindTex(4, GL12.GL_TEXTURE_3D, flow);
        bindTex(5, GL12.GL_TEXTURE_3D, noise);
        if (sim.flight) bindTex(10, GL12.GL_TEXTURE_3D, sim.surfaceDistance);
        else {
            bindTex(9, GL12.GL_TEXTURE_3D, sim.rock != 0 ? sim.rock : sim.mask);
            bindTex(8, GL12.GL_TEXTURE_3D, sim.tiles);
            GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, sim.fragments);
            GpuBindings.prepareStorage();
        }
        if (sim.mask != 0) bindTex(11, GL12.GL_TEXTURE_3D, sim.mask);
    }

    void rasterize(GeodeImpactSim sim) {
        int program = programs[COLLISION];
        GpuBindings.program(program);
        StormCollisionRuntime.bindImpact(program);
        GL33.glBindSampler(1, 0);
        // StormCollisionGpu.bind already supplies the integer section translation.
        var space = ParticleSpace.stagedEffects();
        f3(program, "uOrigin", space.localX(sim.originX), space.localY(sim.originY), space.localZ(sim.originZ));
        f3(program, "uBox", sim.bounds.getXsize(), sim.bounds.getYsize(), sim.bounds.getZsize());
        grid(program, "uVelGrid", sim, sim.preset.velocity());
        bindImage(0, sim.mask, GL42.GL_WRITE_ONLY, MASK);
        dispatch(program, sim, sim.preset.velocity());
        StormCollisionRuntime.submitted();
    }

    /** Read the last completed flight before the residual wake gets another wind step. */
    void transfer(GeodeLaunch flight, GeodeImpactState state) {
        resample(state, flight.sim, flight);
        flight.transferred = state.sim.bounds;
    }

    void coarsen(GeodeImpactState state, int stage) {
        var previous = state.sim;
        var next = state.initial.atStage(stage);
        state.stage = stage;
        state.nextRaster = 0;
        if (next.gas() == previous.preset.gas()) {
            previous.preset = next;
            return;
        }
        state.rasterRevision = Long.MIN_VALUE;
        state.sim = previous.coarser(next);
        try {
            resample(state, previous, null);
            lights(state);
        } finally {
            previous.close();
        }
    }

    private void resample(GeodeImpactState state, GeodeImpactSim old, GeodeLaunch source) {
        int program = programs[TRANSFER];
        var sim = state.sim;
        common(program, state);
        GpuUniforms.setIntUniform(program, "uFromFlight", source == null ? 0 : 1);
        if (source != null) {
            flightBasis(program, source);
            GpuUniforms.setFloatUniform(program, "uRatio", source.scale / state.look.scale());
            GpuUniforms.setFloatUniform(program, "uInlet", Math.clamp(source.speed / source.scale, 13f, 25f));
        }
        bindTex(12, GL12.GL_TEXTURE_3D, old.gasA);
        bindTex(3, GL12.GL_TEXTURE_3D, old.velA);
        bindImage(0, sim.gasA, GL42.GL_WRITE_ONLY, GAS_G);
        bindImage(1, sim.velA, GL42.GL_WRITE_ONLY, GAS_G);
        dispatch(program, sim, sim.preset.gas());
    }

    private void fragments(GeodeImpactState state) {
        var sim = state.sim;
        GL42.glMemoryBarrier(GL42.GL_TEXTURE_UPDATE_BARRIER_BIT);
        GL44.glClearTexImage(sim.tiles, 0, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_INT, (ByteBuffer) null);
        if (state.fragmentCount() == 0) return;
        int program = programs[SHARDS];
        common(program, state);
        GpuUniforms.setIntUniform(program, "uRealCount", state.trailCount);
        GpuUniforms.setIntUniform(program, "uFineDebris", state.bodyId != null ? 1 : 0);
        if (state.trailCount > 0) {
            GL42.glMemoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
            GL45.glNamedBufferSubData(sim.fragments, 64L * state.fragmentCount(), state.trails);
        }
        lookUniforms(program, state.look);
        GpuBindings.program(program);
        bindTex(3, GL12.GL_TEXTURE_3D, sim.velA);
        bindImage(0, sim.tiles, GL42.GL_READ_WRITE, GL30.GL_R32UI);
        GL43.glDispatchCompute(1, 1, 1);
        barrier();
    }

    int scratchFor(GeodeImpactSim sim) { return sim.scratch(scratch); }

    void step(GeodeVolume state) {
        var sim = state.sim;
        if (state instanceof GeodeLaunch launch) {
            ensureLaunchPrograms();
            uploadPlot(launch);
        } else if (state instanceof GeodeImpactState impact) {
            if (state.simTime <= .55 && sim.rock == 0 && !impact.dissipating) sim.rock = uploadCells(impact.body.cells());
            if (state.simTime > .55 && sim.rock != 0) {
                GpuObjectNames.deleteTexture(sim.rock);
                sim.rock = 0;
            }
        }
        int gasSource = programs[sim.flight ? LAUNCH_GAS : SOURCES];
        int velocitySource = programs[sim.flight ? LAUNCH_VEL : VEL_SOURCES];
        fields(sim);
        if (state instanceof GeodeImpactState impact) fragments(impact);
        int gasTmp = scratchFor(sim);
        var p = sim.preset;
        common(programs[ADVECT_GAS], state);
        GpuBindings.program(programs[ADVECT_GAS]);
        GpuUniforms.setIntUniform(programs[ADVECT_GAS], "uPass", 0);
        bindTex(3, GL12.GL_TEXTURE_3D, sim.velA);
        bindTex(12, GL12.GL_TEXTURE_3D, sim.gasA);
        bindImage(0, gasTmp, GL42.GL_WRITE_ONLY, GAS_G);
        dispatch(programs[ADVECT_GAS], sim, p.gas());

        GpuUniforms.setIntUniform(programs[ADVECT_GAS], "uPass", 1);
        bindTex(12, GL12.GL_TEXTURE_3D, sim.gasA);
        bindTex(13, GL12.GL_TEXTURE_3D, gasTmp);
        bindImage(0, sim.gasB, GL42.GL_WRITE_ONLY, GAS_G);
        dispatch(programs[ADVECT_GAS], sim, p.gas());

        common(gasSource, state);
        if (state instanceof GeodeImpactState impact) lookUniforms(gasSource, impact.look);
        bindTex(3, GL12.GL_TEXTURE_3D, sim.velA);
        bindTex(12, GL12.GL_TEXTURE_3D, sim.gasB);
        bindImage(0, sim.gasA, GL42.GL_WRITE_ONLY, GAS_G);
        dispatch(gasSource, sim, p.gas());

        common(programs[ADVECT_VEL], state);
        bindTex(3, GL12.GL_TEXTURE_3D, sim.velA);
        bindImage(0, sim.velB, GL42.GL_WRITE_ONLY, GAS_G);
        dispatch(programs[ADVECT_VEL], sim, p.velocity());

        common(velocitySource, state);
        if (state instanceof GeodeImpactState impact) lookUniforms(velocitySource, impact.look);
        bindTex(3, GL12.GL_TEXTURE_3D, sim.velB);
        bindTex(12, GL12.GL_TEXTURE_3D, sim.gasA);
        bindImage(0, sim.velA, GL42.GL_WRITE_ONLY, GAS_G);
        dispatch(velocitySource, sim, p.velocity());

        common(programs[CURL], state);
        bindTex(3, GL12.GL_TEXTURE_3D, sim.velA);
        bindImage(0, sim.curl, GL42.GL_WRITE_ONLY, GAS_G);
        dispatch(programs[CURL], sim, p.velocity());

        common(programs[CONFINE], state);
        GpuUniforms.setFloatUniform(programs[CONFINE], "uConfine", sim.flight ? 24f : 13f);
        GpuUniforms.setFloatUniform(programs[CONFINE], "uTurbulence", sim.flight ? 55f : 19f);
        GpuUniforms.setFloatUniform(programs[CONFINE], "uViscosity", .03f);
        bindTex(3, GL12.GL_TEXTURE_3D, sim.velA);
        bindTex(12, GL12.GL_TEXTURE_3D, sim.gasA);
        bindImage(1, sim.curl, GL42.GL_READ_ONLY, GAS_G);
        bindImage(0, sim.velB, GL42.GL_WRITE_ONLY, GAS_G);
        dispatch(programs[CONFINE], sim, p.velocity());

        common(programs[DIVERGENCE], state);
        bindTex(3, GL12.GL_TEXTURE_3D, sim.velB);
        bindImage(0, sim.prsA, GL42.GL_READ_ONLY, PRS_F);
        bindImage(1, sim.prsB, GL42.GL_WRITE_ONLY, PRS_F);
        dispatch(programs[DIVERGENCE], sim, p.velocity());

        common(programs[JACOBI], state);
        // The reference performs one final pass into A for projection and the next warm start.
        for (int i = 0; i <= p.jacobi(); i++) {
            int src = (i & 1) == 0 ? sim.prsB : sim.prsA;
            int dst = (i & 1) == 0 ? sim.prsA : sim.prsB;
            GpuBindings.program(programs[JACOBI]);
            bindImage(0, src, GL42.GL_READ_ONLY, PRS_F);
            bindImage(1, dst, GL42.GL_WRITE_ONLY, PRS_F);
            dispatch(programs[JACOBI], sim, p.velocity());
        }

        common(programs[PROJECT], state);
        bindTex(3, GL12.GL_TEXTURE_3D, sim.velB);
        bindImage(0, sim.prsA, GL42.GL_READ_ONLY, PRS_F);
        bindImage(1, sim.velA, GL42.GL_WRITE_ONLY, GAS_G);
        dispatch(programs[PROJECT], sim, p.velocity());
    }

    void lights(GeodeVolume state) {
        var sim = state.sim;
        fields(sim);
        var p = sim.preset;
        int iterations = 12;
        if (state instanceof GeodeImpactState impact) {
            iterations = impact.stage == 0 ? 12 : impact.stage == 1 ? 6 : 0;
            int tiles = programs[TILES];
            common(tiles, state);
            GpuBindings.program(tiles);
            bindTex(12, GL12.GL_TEXTURE_3D, sim.gasA);
            bindImage(0, sim.tiles, GL42.GL_READ_WRITE, GL30.GL_R32UI);
            GL43.glDispatchCompute(p.farLight(), p.farLight(), p.farLight());
            barrier();
        }
        common(programs[LIGHT_NEAR], state);
        bindTex(12, GL12.GL_TEXTURE_3D, sim.gasA);
        for (int i = 0; i < iterations; i++) {
            int src = (i & 1) == 0 ? sim.lightA : sim.lightB;
            int dst = (i & 1) == 0 ? sim.lightB : sim.lightA;
            bindImage(0, src, GL42.GL_READ_ONLY, GAS_G);
            bindImage(1, dst, GL42.GL_WRITE_ONLY, GAS_G);
            dispatch(programs[LIGHT_NEAR], sim, p.nearLight());
        }
        common(programs[LIGHT_FAR], state);
        bindTex(13, GL12.GL_TEXTURE_3D, sim.lightA);
        for (int i = 0; i < iterations; i++) {
            int src = (i & 1) == 0 ? sim.farA : sim.farB;
            int dst = (i & 1) == 0 ? sim.farB : sim.farA;
            bindImage(0, src, GL42.GL_READ_ONLY, GAS_G);
            bindImage(1, dst, GL42.GL_WRITE_ONLY, GAS_G);
            dispatch(programs[LIGHT_FAR], sim, p.farLight());
        }
        common(programs[KEY], state);
        bindImage(0, sim.keyT, GL42.GL_WRITE_ONLY, GL30.GL_R16F);
        dispatch(programs[KEY], sim, p.velocity());
    }

    private static void flightBasis(int program, GeodeLaunch launch) {
        f3(program, "uAft", launch.aft.x, launch.aft.y, launch.aft.z);
        f3(program, "uUp", launch.up.x, launch.up.y, launch.up.z);
        GpuUniforms.setFloatUniform(program, "uScale", launch.scale);
        GpuUniforms.setIntUniform(program, "uPreview", launch.preview() && launch.emitting() ? 1 : 0);
    }

    void march(GeodeVolume state, Matrix4fc inverseViewProjection,
               double cameraX, double cameraY, double cameraZ, long frame, int depth, float scaleX, float scaleY, float jitterX, float jitterY) {
        var sim = state.sim;
        int program = programs[sim.flight ? LAUNCH_MARCH : MARCH];
        GpuBindings.program(program);
        common(program, state);
        if (state instanceof GeodeLaunch launch) {
            var center = launch.center();
            f3(program, "uOrigin", center.x - cameraX, center.y - cameraY, center.z - cameraZ);
            flightBasis(program, launch);
            var box = launch.transferred;
            int handoff = GpuUniforms.loc(program, "uHandoff");
            if (box == null) GpuUniforms.uniform4f(program, handoff, 0, 0, 0, 0);
            else GpuUniforms.uniform4f(program, handoff,
                    (float) ((box.minX - center.x) / launch.scale), (float) ((box.minY - center.y) / launch.scale),
                    (float) ((box.minZ - center.z) / launch.scale), (float) (box.getXsize() / launch.scale));
            fields(sim);
        } else if (state instanceof GeodeImpactState impact) {
            fields(sim);
            lookUniforms(program, impact.look);
            double scale = impact.look.scale();
            f3(program, "uOrigin", (sim.originX - cameraX) / scale, (sim.originY - cameraY) / scale, (sim.originZ - cameraZ) / scale);
            f3(program, "uBlast", (sim.blastX - cameraX) / scale, (sim.blastY - cameraY) / scale, (sim.blastZ - cameraZ) / scale);
            GpuUniforms.setFloatUniform(program, "uFlashEnd", GeodeImpactLook.FLASH_END);
            GpuUniforms.setFloatUniform(program, "uFireGain", impact.fireGain());
        }
        GpuUniforms.uniform2i(program, GpuUniforms.loc(program, "uMarchSize"), sim.marchW, sim.marchH);
        GpuUniforms.setIntUniform(program, "uSteps", sim.preset.steps());
        GpuUniforms.setUIntUniform(program, "uFrame", (int) (frame & 63));
        GpuUniforms.setFloatUniform(program, "uVisibility", state.visibility());
        setMatrix(program, "uInvViewProj", inverseViewProjection);
        GpuUniforms.uniform4f(program, GpuUniforms.loc(program, "uRaster"), scaleX, scaleY, jitterX, jitterY);
        GpuBindings.texture(3, GL11.GL_TEXTURE_2D, depth);
        GL33.glBindSampler(3, rawDepthSampler());
        bindTex(12, GL12.GL_TEXTURE_3D, sim.gasA);
        bindTex(13, GL12.GL_TEXTURE_3D, sim.lightA);
        bindTex(14, GL12.GL_TEXTURE_3D, sim.farA);
        bindTex(15, GL12.GL_TEXTURE_3D, sim.keyT);
        bindScreenImage(0, sim.raw, GL42.GL_WRITE_ONLY);
        dispatch2D(program, sim.marchW, sim.marchH);
    }

    void temporal(GeodeImpactSim sim, boolean cameraCut) {
        int program = programs[TEMPORAL];
        GpuBindings.program(program);
        GpuUniforms.setIntUniform(program, "uReset", sim.resetHistory(cameraCut));
        GpuUniforms.uniform2i(program, GpuUniforms.loc(program, "uSize"), sim.marchW, sim.marchH);
        bindScreenImage(0, sim.raw, GL42.GL_READ_ONLY);
        bindScreenImage(1, sim.out, GL42.GL_READ_ONLY);
        bindScreenImage(2, sim.history, GL42.GL_WRITE_ONLY);
        dispatch2D(program, sim.marchW, sim.marchH);
        int previous = sim.out;
        sim.out = sim.history;
        sim.history = previous;
        sim.historyValid = true;
    }

    void combine(GeodeVolume[] layers, int count, int combined, int width, int height) {
        int program = programs[COMBINE];
        GpuBindings.program(program);
        GpuUniforms.uniform2i(program, GpuUniforms.loc(program, "uSize"), width, height);
        GpuUniforms.setIntUniform(program, "uLayers", count);
        for (int i = 0; i < count; i++) bindTex(i, GL11.GL_TEXTURE_2D, layers[i].sim.out);
        bindScreenImage(2, combined, GL42.GL_WRITE_ONLY);
        dispatch2D(program, width, height);
    }

    void sparksUpdate(GeodeVolume state) {
        var sim = state.sim;
        fields(sim);
        int program = programs[SPARKS_SIM];
        int count = state.sparkCount();
        common(program, state);
        if (state instanceof GeodeImpactState impact) lookUniforms(program, impact.look);
        double scale = state instanceof GeodeImpactState s ? s.look.scale() : 1;
        f3(program, "uOrigin", (sim.originX - sim.blastX) / scale, (sim.originY - sim.blastY) / scale, (sim.originZ - sim.blastZ) / scale);
        f3(program, "uBlast", 0, 0, 0);
        GpuBindings.program(program);
        GpuUniforms.setIntUniform(program, "uSparkCount", count);
        GpuUniforms.setFloatUniform(program, "uEmitEnd", GeodeImpactLook.SPARK_EMIT_END);
        GpuUniforms.setFloatUniform(program, "uSparkEnd", (float) GeodeImpactLook.SPARK_END);
        bindTex(3, GL12.GL_TEXTURE_3D, sim.velA);
        if (sim.flight) bindTex(12, GL12.GL_TEXTURE_3D, sim.gasA);
        GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, sim.sparks);
        GpuBindings.prepareStorage();
        GL43.glDispatchCompute((count + 63) / 64, 1, 1);
        GL42.glMemoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT);
    }

    void beginSparkLayer(int volume) {
        GL42.glMemoryBarrier(GL42.GL_FRAMEBUFFER_BARRIER_BIT);
        GL45.glNamedFramebufferTexture(sparkFramebuffer, GL30.GL_COLOR_ATTACHMENT0, volume, 0);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, sparkFramebuffer);
    }

    void endSparkLayer() {
        GL45.glNamedFramebufferTexture(sparkFramebuffer, GL30.GL_COLOR_ATTACHMENT0, 0, 0);
        GL42.glMemoryBarrier(GL42.GL_TEXTURE_FETCH_BARRIER_BIT);
    }

    void sparksDraw(GeodeVolume state, Matrix4fc viewProjection, int width, int height,
                    double cameraX, double cameraY, double cameraZ, int depth, float sx, float sy, float jx, float jy) {
        var sim = state.sim;
        int program = programs[SPARKS_DRAW];
        GpuBindings.program(program);
        GL30.glBindVertexArray(vao);
        GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, sim.sparks);
        GpuBindings.prepareStorage();
        setMatrix(program, "uViewProjection", viewProjection);
        GpuUniforms.setIntUniform(program, "uFlight", sim.flight ? 1 : 0);
        if (state instanceof GeodeLaunch launch) {
            var center = launch.center();
            flightBasis(program, launch);
            if (launch.preview()) {
                plotUniforms(program, launch.plotRotation, launch.pivot, launch.pitch, 1);
                bindTex(11, GL12.GL_TEXTURE_3D, sim.mask);
            }
            f3(program, "uCamera", cameraX - center.x, cameraY - center.y, cameraZ - center.z);
        } else {
            GpuUniforms.setFloatUniform(program, "uScale", ((GeodeImpactState) state).look.scale());
            f3(program, "uCamera", cameraX - sim.blastX, cameraY - sim.blastY, cameraZ - sim.blastZ);
        }
        GpuUniforms.uniform2i(program, GpuUniforms.loc(program, "uSize"), width, height);
        GpuUniforms.setFloatUniform(program, "uVisibility", state.visibility());
        GpuUniforms.uniform4f(program, GpuUniforms.loc(program, "uRaster"), sx, sy, jx, jy);
        GpuBindings.texture(4, GL11.GL_TEXTURE_2D, depth);
        GL33.glBindSampler(4, rawDepthSampler());
        GL31.glDrawArraysInstanced(GL11.GL_TRIANGLES, 0, 6, state.sparkCount());
        GL30.glBindVertexArray(0);
    }

    private static void setMatrix(int program, String name, Matrix4fc matrix) {
        int location = GpuUniforms.loc(program, name);
        if (location < 0) return;
        GpuBindings.program(program);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            GL20.glUniformMatrix4fv(location, false, matrix.get(stack.mallocFloat(16)));
        }
    }

    @Override
    public void close() {
        for (int program : programs) {
            if (program != 0) {
                GpuShaderCompiler.forget(program);
                GpuBindings.forgetProgram(program);
                GpuUniforms.clearUniformProgram(program);
                com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferRetirement.retiringProgram(program);
                GL20.glDeleteProgram(program);
            }
        }
        java.util.Arrays.fill(programs, 0);
        if (flow != 0) GpuObjectNames.deleteTexture(flow);
        if (noise != 0) GpuObjectNames.deleteTexture(noise);
        if (depthSampler != 0) GL33.glDeleteSamplers(depthSampler);
        depthSampler = 0;
        GpuObjectNames.deleteVertexArray(vao);
        if (sparkFramebuffer != 0) GL30.glDeleteFramebuffers(sparkFramebuffer);
        flow = noise = vao = sparkFramebuffer = 0;
    }
}
