package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.allaystorm.StormCollisionRuntime;
import com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderResources;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms;
import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4fc;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.*;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.function.Function;

/** Owns the impact programs, shared flow/noise fields and the scene depth snapshot. */
final class GeodeImpactGpu implements AutoCloseable {
    private static final int GAS_G = GL30.GL_RGBA16F, PRS_F = GL30.GL_RGBA32F, MASK = GL30.GL_R8UI;
    private final Function<String, String> shaders = GpuShaderResources.loader(CreateManaIndustry.MODID, "shaders/geodeimpact/");
    private final Function<String, String> chunks = GpuShaderResources.loader(CreateManaIndustry.MODID, "shaders/particles/");
    private final int[] programs = new int[19];
    private static final int ADVECT_GAS = 0, SOURCES = 1, ADVECT_VEL = 2, VEL_SOURCES = 3, CURL = 4, CONFINE = 5,
            DIVERGENCE = 6, JACOBI = 7, PROJECT = 8, LIGHT_NEAR = 9, LIGHT_FAR = 10, KEY = 11, MARCH = 12,
            TEMPORAL = 13, COLLISION = 14, SPARKS_SIM = 15, COMPOSITE = 16, SPARKS_DRAW = 17, COMBINE = 18;
    private int flow, noise, depthCopy, depthWidth, depthHeight, depthFormat;
    private int vao, sparkFramebuffer;

    GeodeImpactGpu() {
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
            programs[COMBINE] = GpuShaderCompiler.compute("geode impact combine", shaders.apply("combine.comp"));
            String collision = "#version 450 core\n"
                    + "#define CMI_RESOURCE_SAMPLER_STORM_MOVING " + GpuResourceConstants.SAMPLER_STORM_MOVING + "\n"
                    + "#define CMI_RESOURCE_STORM_MOVING_WORDS " + GpuResourceConstants.STORM_MOVING_WORDS + "u\n"
                    + chunks.apply("chunks/storm_collision.glsl") + "\n"
                    + shaders.apply("collision_raster.comp") + "\n";
            programs[COLLISION] = GpuShaderCompiler.compute("geode impact collision", collision);
            programs[SPARKS_SIM] = GpuShaderCompiler.compute("geode impact sparks sim", shaders.apply("sparks_sim.comp"));
            programs[COMPOSITE] = GpuShaderCompiler.graphics("geode impact composite",
                    shaders.apply("composite.vsh"), shaders.apply("composite.fsh"));
            programs[SPARKS_DRAW] = GpuShaderCompiler.graphics("geode impact sparks",
                    shaders.apply("sparks.vsh"), shaders.apply("sparks.fsh"));
            vao = GL45.glCreateVertexArrays();
            sparkFramebuffer = GL45.glCreateFramebuffers();
            GpuBindings.bind(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
            GL11.glPixelStorei(GL12.GL_UNPACK_IMAGE_HEIGHT, 0);
            GL11.glPixelStorei(GL12.GL_UNPACK_SKIP_IMAGES, 0);
            flow = bakeFlow();
            noise = bakeNoise();
        } catch (RuntimeException | LinkageError failure) {
            close();
            throw failure;
        }
    }

    static int texture3D(int size, int internal, int format, int type, boolean linear) {
        int texture = GL45.glCreateTextures(GL12.GL_TEXTURE_3D);
        GL45.glTextureStorage3D(texture, 1, internal, size, size, size);
        checkStorage(texture, size);
        GL45.glTextureParameteri(texture, GL11.GL_TEXTURE_MIN_FILTER, linear ? GL11.GL_LINEAR : GL11.GL_NEAREST);
        GL45.glTextureParameteri(texture, GL11.GL_TEXTURE_MAG_FILTER, linear ? GL11.GL_LINEAR : GL11.GL_NEAREST);
        GL45.glTextureParameteri(texture, GL12.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL45.glTextureParameteri(texture, GL12.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL45.glTextureParameteri(texture, GL12.GL_TEXTURE_WRAP_R, GL12.GL_CLAMP_TO_EDGE);
        GL44.glClearTexImage(texture, 0, format, type, (ByteBuffer) null);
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
        throw new IllegalStateException("GPU could not allocate a geode impact texture of width " + width);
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
        double[] kx = new double[modes], ky = new double[modes], kz = new double[modes];
        double[] ax = new double[modes], ay = new double[modes], az = new double[modes], ph = new double[modes];
        int found = 0;
        while (found < modes) {
            seed = (seed * 1664525L + 1013904223L) & 0xffffffffL;
            double rx = ((seed >>> 8) & 0xffffff) / 16777216.0;
            seed = (seed * 1664525L + 1013904223L) & 0xffffffffL;
            double ry = ((seed >>> 8) & 0xffffff) / 16777216.0;
            seed = (seed * 1664525L + 1013904223L) & 0xffffffffL;
            double rz = ((seed >>> 8) & 0xffffff) / 16777216.0;
            double ix = Math.round(rx * 20 - 10), iy = Math.round(ry * 20 - 10), iz = Math.round(rz * 20 - 10);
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
        float[] field = new float[size * size * size * 3];
        double peak = 0;
        int at = 0;
        for (int z = 0; z < size; z++) for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) {
            double vx = 0, vy = 0, vz = 0;
            for (int i = 0; i < modes; i++) {
                double c = Math.cos(((kx[i] * x + ky[i] * y + kz[i] * z) / size) * Math.PI * 2 + ph[i]);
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

    /** Snapshot of the main depth buffer; the raymarch stops at the scene surface. */
    boolean copyDepth() {
        var target = Minecraft.getInstance().getMainRenderTarget();
        int framebuffer = target.frameBufferId, source = target.getDepthTextureId();
        int width = target.width, height = target.height;
        if (width <= 0 || height <= 0 || framebuffer <= 0 || !GL11.glIsTexture(source)
                || GL45.glGetNamedFramebufferAttachmentParameteri(framebuffer, GL30.GL_DEPTH_ATTACHMENT,
                        GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME) != source
                || GL45.glGetTextureLevelParameteri(source, 0, GL11.GL_TEXTURE_WIDTH) != width
                || GL45.glGetTextureLevelParameteri(source, 0, GL11.GL_TEXTURE_HEIGHT) != height
                || GL45.glGetTextureLevelParameteri(source, 0, GL32.GL_TEXTURE_SAMPLES) != 0) return false;
        int sourceFormat = GL45.glGetTextureLevelParameteri(source, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
        boolean unsized = sourceFormat == GL11.GL_DEPTH_COMPONENT;
        int format = unsized ? GL30.GL_DEPTH_COMPONENT32F : sourceFormat;
        if (format != GL14.GL_DEPTH_COMPONENT16 && format != GL14.GL_DEPTH_COMPONENT24
                && format != GL14.GL_DEPTH_COMPONENT32 && format != GL30.GL_DEPTH_COMPONENT32F
                && format != GL30.GL_DEPTH24_STENCIL8 && format != GL30.GL_DEPTH32F_STENCIL8) return false;
        if (depthCopy == 0 || depthWidth != width || depthHeight != height || depthFormat != format) {
            releaseDepth();
            depthCopy = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
            if (depthCopy == 0) return false;
            GL45.glTextureStorage2D(depthCopy, 1, format, width, height);
            GL45.glTextureParameteri(depthCopy, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL45.glTextureParameteri(depthCopy, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            depthWidth = width;
            depthHeight = height;
            depthFormat = format;
        }
        if (unsized) {
            int readFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, framebuffer);
            try {
                GL45.glCopyTextureSubImage2D(depthCopy, 0, 0, 0, 0, 0, width, height);
            } finally {
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFramebuffer);
            }
        } else {
            GL43.glCopyImageSubData(source, GL11.GL_TEXTURE_2D, 0, 0, 0, 0,
                    depthCopy, GL11.GL_TEXTURE_2D, 0, 0, 0, 0, width, height, 1);
        }
        GL42.glMemoryBarrier(GL42.GL_TEXTURE_UPDATE_BARRIER_BIT | GL42.GL_TEXTURE_FETCH_BARRIER_BIT);
        return true;
    }

    private void releaseDepth() {
        GpuObjectNames.deleteTexture(depthCopy);
        depthCopy = 0;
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

    private void dispatch(int program, int size) {
        GpuBindings.program(program);
        int groups = (size + 3) / 4;
        GL43.glDispatchCompute(groups, groups, groups);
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

    private static void box(int program) {
        double size = GeodeImpactPreset.BOX_SIZE;
        f3(program, "uBox", size, size, size);
    }

    private static void cubeGrid(int program, String name, int size) {
        GpuUniforms.uniform3i(program, GpuUniforms.loc(program, name), size, size, size);
    }

    private static void lookUniforms(int program, GeodeImpactLook look) {
        GpuUniforms.uniform4f(program, GpuUniforms.loc(program, "uShape"), look.fireRadius(),
                look.flameHeight(), look.smokeHeight(), look.dustRadius());
        GpuUniforms.setFloatUniform(program, "uStrength", look.strength());
        GpuUniforms.setFloatUniform(program, "uPeak", GeodeImpactLook.PEAK);
    }

    private void common(int program, GeodeImpactSim sim, float dt, float time, GeodeImpactState state) {
        var p = sim.preset;
        f3(program, "uOrigin", 0, 0, 0);
        box(program);
        cubeGrid(program, "uGrid", p.gas());
        cubeGrid(program, "uVelGrid", p.velocity());
        cubeGrid(program, "uLightGrid", p.nearLight());
        cubeGrid(program, "uFarGrid", p.farLight());
        GpuUniforms.setFloatUniform(program, "uDt", dt);
        GpuUniforms.setFloatUniform(program, "uTime", time);
        GpuUniforms.setUIntUniform(program, "uSeed", state.seed);
        f3(program, "uBlast", sim.blastX - sim.originX, sim.blastY - sim.originY, sim.blastZ - sim.originZ);
        GpuUniforms.setFloatUniform(program, "uDissipate", state.dissipating ? 1f : 0f);
        GpuUniforms.setIntUniform(program, "uSteam", state.mode == GeodeImpactMode.STEAM ? 1 : 0);
        bindTex(4, GL12.GL_TEXTURE_3D, flow);
        bindTex(5, GL12.GL_TEXTURE_3D, noise);
        bindTex(11, GL12.GL_TEXTURE_3D, sim.mask);
    }

    void rasterize(GeodeImpactSim sim) {
        int program = programs[COLLISION];
        GpuBindings.program(program);
        StormCollisionRuntime.bindImpact(program);
        GL33.glBindSampler(1, 0);
        f3(program, "uOrigin", sim.originX, sim.originY, sim.originZ);
        box(program);
        cubeGrid(program, "uVelGrid", sim.preset.velocity());
        bindImage(0, sim.mask, GL42.GL_WRITE_ONLY, MASK);
        dispatch(program, sim.preset.velocity());
        StormCollisionRuntime.submitted();
    }

    void step(GeodeImpactSim sim, GeodeImpactState state, float dt, float time) {
        var p = sim.preset;
        common(programs[ADVECT_GAS], sim, dt, time, state);
        GpuBindings.program(programs[ADVECT_GAS]);
        GpuUniforms.setIntUniform(programs[ADVECT_GAS], "uPass", 0);
        bindTex(3, GL12.GL_TEXTURE_3D, sim.velA);
        bindTex(12, GL12.GL_TEXTURE_3D, sim.gasA);
        bindImage(0, sim.gasTmp, GL42.GL_WRITE_ONLY, GAS_G);
        dispatch(programs[ADVECT_GAS], p.gas());

        GpuUniforms.setIntUniform(programs[ADVECT_GAS], "uPass", 1);
        bindTex(12, GL12.GL_TEXTURE_3D, sim.gasA);
        bindTex(13, GL12.GL_TEXTURE_3D, sim.gasTmp);
        bindImage(0, sim.gasB, GL42.GL_WRITE_ONLY, GAS_G);
        dispatch(programs[ADVECT_GAS], p.gas());

        common(programs[SOURCES], sim, dt, time, state);
        lookUniforms(programs[SOURCES], state.look);
        bindTex(3, GL12.GL_TEXTURE_3D, sim.velA);
        bindTex(12, GL12.GL_TEXTURE_3D, sim.gasB);
        bindImage(0, sim.gasA, GL42.GL_WRITE_ONLY, GAS_G);
        dispatch(programs[SOURCES], p.gas());

        common(programs[ADVECT_VEL], sim, dt, time, state);
        bindTex(3, GL12.GL_TEXTURE_3D, sim.velA);
        bindImage(0, sim.velB, GL42.GL_WRITE_ONLY, GAS_G);
        dispatch(programs[ADVECT_VEL], p.velocity());

        common(programs[VEL_SOURCES], sim, dt, time, state);
        lookUniforms(programs[VEL_SOURCES], state.look);
        bindTex(3, GL12.GL_TEXTURE_3D, sim.velB);
        bindTex(12, GL12.GL_TEXTURE_3D, sim.gasA);
        bindImage(0, sim.velA, GL42.GL_WRITE_ONLY, GAS_G);
        dispatch(programs[VEL_SOURCES], p.velocity());

        common(programs[CURL], sim, dt, time, state);
        bindTex(3, GL12.GL_TEXTURE_3D, sim.velA);
        bindImage(0, sim.curl, GL42.GL_WRITE_ONLY, GAS_G);
        dispatch(programs[CURL], p.velocity());

        common(programs[CONFINE], sim, dt, time, state);
        GpuUniforms.setFloatUniform(programs[CONFINE], "uConfine", 24f);
        GpuUniforms.setFloatUniform(programs[CONFINE], "uTurbulence", 55f);
        GpuUniforms.setFloatUniform(programs[CONFINE], "uViscosity", .03f);
        bindTex(3, GL12.GL_TEXTURE_3D, sim.velA);
        bindTex(12, GL12.GL_TEXTURE_3D, sim.gasA);
        bindImage(1, sim.curl, GL42.GL_READ_ONLY, GAS_G);
        bindImage(0, sim.velB, GL42.GL_WRITE_ONLY, GAS_G);
        dispatch(programs[CONFINE], p.velocity());

        common(programs[DIVERGENCE], sim, dt, time, state);
        bindTex(3, GL12.GL_TEXTURE_3D, sim.velB);
        bindImage(0, sim.prsA, GL42.GL_READ_ONLY, PRS_F);
        bindImage(1, sim.prsB, GL42.GL_WRITE_ONLY, PRS_F);
        dispatch(programs[DIVERGENCE], p.velocity());

        // The reference performs one final pass into A for projection and the next warm start.
        for (int i = 0; i <= p.jacobi(); i++) {
            int src = (i & 1) == 0 ? sim.prsB : sim.prsA;
            int dst = (i & 1) == 0 ? sim.prsA : sim.prsB;
            GpuBindings.program(programs[JACOBI]);
            bindImage(0, src, GL42.GL_READ_ONLY, PRS_F);
            bindImage(1, dst, GL42.GL_WRITE_ONLY, PRS_F);
            dispatch(programs[JACOBI], p.velocity());
        }

        common(programs[PROJECT], sim, dt, time, state);
        bindTex(3, GL12.GL_TEXTURE_3D, sim.velB);
        bindImage(0, sim.prsA, GL42.GL_READ_ONLY, PRS_F);
        bindImage(1, sim.velA, GL42.GL_WRITE_ONLY, GAS_G);
        dispatch(programs[PROJECT], p.velocity());
    }

    void lights(GeodeImpactSim sim, GeodeImpactState state) {
        var p = sim.preset;
        common(programs[LIGHT_NEAR], sim, 0f, (float) state.simTime, state);
        for (int i = 0; i < 12; i++) {
            int src = (i & 1) == 0 ? sim.lightA : sim.lightB;
            int dst = (i & 1) == 0 ? sim.lightB : sim.lightA;
            bindTex(12, GL12.GL_TEXTURE_3D, sim.gasA);
            bindImage(0, src, GL42.GL_READ_ONLY, GAS_G);
            bindImage(1, dst, GL42.GL_WRITE_ONLY, GAS_G);
            dispatch(programs[LIGHT_NEAR], p.nearLight());
        }
        common(programs[LIGHT_FAR], sim, 0f, (float) state.simTime, state);
        for (int i = 0; i < 12; i++) {
            int src = (i & 1) == 0 ? sim.farA : sim.farB;
            int dst = (i & 1) == 0 ? sim.farB : sim.farA;
            bindTex(13, GL12.GL_TEXTURE_3D, sim.lightA);
            bindImage(0, src, GL42.GL_READ_ONLY, GAS_G);
            bindImage(1, dst, GL42.GL_WRITE_ONLY, GAS_G);
            dispatch(programs[LIGHT_FAR], p.farLight());
        }
        common(programs[KEY], sim, 0f, (float) state.simTime, state);
        bindTex(12, GL12.GL_TEXTURE_3D, sim.gasA);
        bindImage(0, sim.keyT, GL42.GL_WRITE_ONLY, GAS_G);
        dispatch(programs[KEY], p.velocity());
    }

    void march(GeodeImpactSim sim, GeodeImpactState state, Matrix4fc inverseViewProjection,
               double cameraX, double cameraY, double cameraZ, long frame) {
        if (depthCopy == 0) return;
        int program = programs[MARCH];
        GpuBindings.program(program);
        common(program, sim, GeodeImpactClock.STEP_F, (float) state.simTime, state);
        lookUniforms(program, state.look);
        f3(program, "uOrigin", sim.originX - cameraX, sim.originY - cameraY, sim.originZ - cameraZ);
        f3(program, "uBlast", sim.blastX - cameraX, sim.blastY - cameraY, sim.blastZ - cameraZ);
        GpuUniforms.uniform2i(program, GpuUniforms.loc(program, "uMarchSize"), sim.marchW, sim.marchH);
        GpuUniforms.setIntUniform(program, "uSteps", sim.preset.steps());
        GpuUniforms.setUIntUniform(program, "uFrame", (int) (frame & 63));
        GpuUniforms.setFloatUniform(program, "uFlashEnd", GeodeImpactLook.FLASH_END);
        GpuUniforms.setFloatUniform(program, "uVisibility", state.visibility());
        GpuUniforms.setFloatUniform(program, "uFireGain", state.fireGain());
        setMatrix(program, "uInvViewProj", inverseViewProjection);
        bindTex(3, GL11.GL_TEXTURE_2D, depthCopy);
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

    void combine(GeodeImpactSim a, GeodeImpactSim b, int combined, int width, int height) {
        int program = programs[COMBINE];
        GpuBindings.program(program);
        GpuUniforms.uniform2i(program, GpuUniforms.loc(program, "uSize"), width, height);
        GpuUniforms.setIntUniform(program, "uTwoLayers", b == null ? 0 : 1);
        bindTex(0, GL11.GL_TEXTURE_2D, a.out);
        if (b != null) bindTex(1, GL11.GL_TEXTURE_2D, b.out);
        bindScreenImage(2, combined, GL42.GL_WRITE_ONLY);
        dispatch2D(program, width, height);
    }

    void composite(int volume, Matrix4fc inverseViewProjection,
                   GeodeImpactRuntime.LightFrame first, GeodeImpactRuntime.LightFrame second) {
        if (depthCopy == 0) return;
        int program = programs[COMPOSITE];
        GpuBindings.program(program);
        GL30.glBindVertexArray(vao);
        bindTex(3, GL11.GL_TEXTURE_2D, volume);
        bindTex(4, GL11.GL_TEXTURE_2D, depthCopy);
        lightPlacement(program, 0, first);
        lightPlacement(program, 1, second);
        setMatrix(program, "uInvViewProj", inverseViewProjection);
        box(program);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
        GL30.glBindVertexArray(0);
    }

    private static void lightPlacement(int program, int index, GeodeImpactRuntime.LightFrame light) {
        String origin = index == 0 ? "uOriginGain[0]" : "uOriginGain[1]";
        int location = GpuUniforms.loc(program, origin);
        if (light == null) {
            GpuUniforms.uniform4f(program, location, 0f, 0f, 0f, 0f);
            return;
        }
        bindTex(5 + index, GL12.GL_TEXTURE_3D, light.texture());
        GpuUniforms.uniform4f(program, location, (float) light.originX(), (float) light.originY(),
                (float) light.originZ(), light.gain());
        f3(program, index == 0 ? "uBlast[0]" : "uBlast[1]", light.blastX(), light.blastY(), light.blastZ());
    }

    void sparksUpdate(GeodeImpactSim sim, GeodeImpactState state, float dt, float time) {
        int program = programs[SPARKS_SIM];
        int count = state.look.sparkCount();
        common(program, sim, dt, time, state);
        lookUniforms(program, state.look);
        f3(program, "uOrigin", sim.originX - sim.blastX, sim.originY - sim.blastY, sim.originZ - sim.blastZ);
        f3(program, "uBlast", 0, 0, 0);
        GpuBindings.program(program);
        GpuUniforms.setIntUniform(program, "uSparkCount", count);
        GpuUniforms.setFloatUniform(program, "uEmitEnd", GeodeImpactLook.SPARK_EMIT_END);
        GpuUniforms.setFloatUniform(program, "uSparkEnd", (float) GeodeImpactLook.SPARK_END);
        bindTex(3, GL12.GL_TEXTURE_3D, sim.velA);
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

    void sparksDraw(GeodeImpactSim sim, Matrix4fc viewProjection, int count, int width, int height,
                    double cameraX, double cameraY, double cameraZ, float visibility) {
        int program = programs[SPARKS_DRAW];
        GpuBindings.program(program);
        GL30.glBindVertexArray(vao);
        GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, sim.sparks);
        GpuBindings.prepareStorage();
        setMatrix(program, "uViewProjection", viewProjection);
        f3(program, "uCamera", cameraX - sim.blastX, cameraY - sim.blastY, cameraZ - sim.blastZ);
        GpuUniforms.uniform2i(program, GpuUniforms.loc(program, "uSize"), width, height);
        GpuUniforms.setFloatUniform(program, "uVisibility", visibility);
        bindTex(4, GL11.GL_TEXTURE_2D, depthCopy);
        GL31.glDrawArraysInstanced(GL11.GL_TRIANGLES, 0, 6, count);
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
        if (depthCopy != 0) releaseDepth();
        GpuObjectNames.deleteVertexArray(vao);
        if (sparkFramebuffer != 0) GL30.glDeleteFramebuffers(sparkFramebuffer);
        flow = noise = vao = sparkFramebuffer = 0;
    }
}
