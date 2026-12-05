package com.iridium126.createmanaindustry.client.dlss;

import com.iridium126.createmanaindustry.client.particles.engine.spatial.StormGpuDevices;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import java.awt.image.BufferedImage;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import javax.imageio.ImageIO;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryUtil;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL45.*;

/** Same-adapter tests of actual DXR traversal and the three independent NRD algorithms. */
public final class IterationRpDxrNrdGpuValidation {
    private static final int WIDTH = 320, HEIGHT = 192, SAMPLES = 24;

    private IterationRpDxrNrdGpuValidation() {}

    public static void main(String[] args) throws Exception {
        require(glfwInit(), "GLFW unavailable");
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 5);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        long window = glfwCreateWindow(16, 16, "CMI IterationRP DXR and NRD", 0, 0);
        try {
            require(window != 0, "OpenGL 4.5 unavailable");
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            var adapter = StormGpuDevices.renderAdapter();
            require(adapter.luid() != 0 && adapter.nodes() == 1, "OpenGL LUID unavailable");
            Path cache = Path.of("build/iterationrp-rtx/hardware-probe");
            System.out.println(glGetString(GL_RENDERER) + " | " + IterationRpDxr.report(cache));
            checkDxr(cache, adapter.luid());
            checkSharedDxr(cache, adapter.luid());
            checkCompactDxrInputs(cache, adapter.luid());
            benchmarkCompactSubmission(cache, adapter.luid());
            checkCompaction(cache, adapter.luid());
            if (!Arrays.asList(args).contains("--dxr-only")) {
                for (int algorithm = 0; algorithm < 7; algorithm++) checkNrd(cache, adapter.luid(), algorithm);
                checkTransfer(adapter.luid(), false);
                checkTransfer(adapter.luid(), true);
            }
            require(glGetError() == GL_NO_ERROR, "Unexpected OpenGL error");
        } finally {
            if (window != 0) glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private static void checkCompactDxrInputs(Path cache, long luid) throws Exception {
        int width = 32, height = 16, tilesX = width / 4, tilesY = height / 4;
        int capacity = tilesX * tilesY * 4;
        int lookup = glCreateBuffers(), staging = glCreateBuffers();
        int program = GpuShaderCompiler.compute("DXR compact ray producer",
                Files.readString(Path.of("src/main/resources/assets/createmanaindustry/shaders/dlss/iterationrp_dxr_rays.comp")));
        int[] textures = new int[4];
        glCreateTextures(GL_TEXTURE_2D, textures);
        try (var dxr = new IterationRpDxr(cache, luid)) {
            dxr.update(10, 1, new float[]{-8, -8, 1, 8, -8, 1, 0, 8, 1},
                    new float[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0});
            dxr.allocateRaySlots(capacity);
            for (int i = 0; i < textures.length; i++) {
                glTextureStorage2D(textures[i], 1, i < 2 ? GL_R32F : GL_RGBA16F, width, height);
                glBindTextureUnit(i, textures[i]);
                glClearTexImage(textures[i], 0, i < 2 ? GL_RED : GL_RGBA, GL_FLOAT,
                        i < 2 ? new float[]{1f} : new float[]{0.5f, 0.5f, 0.5f, 0.5f});
            }
            for (int i = 0; i < 2; i++)
                glClearTexSubImage(textures[i], 0, 0, 0, 0, width / 2, height, 1, GL_RED, GL_FLOAT, new float[]{0.5f});
            glNamedBufferStorage(lookup, (long) capacity * 4, 0);
            glNamedBufferStorage(staging, (long) capacity * IterationRpDxr.HIT_BYTES, 0);
            glProgramUniform2i(program, glGetUniformLocation(program, "extent"), width, height);
            glProgramUniform2i(program, glGetUniformLocation(program, "tileExtent"), tilesX, tilesY);
            glProgramUniform1i(program, glGetUniformLocation(program, "stride"), 4);
            glProgramUniform1i(program, glGetUniformLocation(program, "header"), capacity * 8);
            var identity = new Matrix4f().get(new float[16]);
            glProgramUniformMatrix4fv(program, glGetUniformLocation(program, "inverseProjection"), false, identity);
            glProgramUniformMatrix4fv(program, glGetUniformLocation(program, "inverseView"), false, identity);
            glProgramUniform3f(program, glGetUniformLocation(program, "lightDirection"), 0, 0, 1);
            int slot = dxr.availableRaySlot(capacity);
            require(slot >= 0, "Compacted DXR slot unavailable");
            var batch = dxr.traceCompact(slot, capacity, rays -> {
                glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 13, lookup);
                glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 14, rays);
                glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT | GL_TEXTURE_UPDATE_BARRIER_BIT);
                glUseProgram(program);
                glDispatchCompute(1, 1, 1);
            });
            glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT | GL_SHADER_STORAGE_BARRIER_BIT);
            int[] header = new int[4];
            glGetNamedBufferSubData(batch.rays(), (long) capacity * IterationRpDxr.SEGMENT_BYTES, header);
            require(header[3] == tilesX / 2 * tilesY * 3 && header[0] == 1, "DXR indirect work interpreted the inactive pixels as rays");
            int[] ids = new int[capacity];
            glGetNamedBufferSubData(lookup, 0, ids);
            require(ids[tilesX / 2 * 4] == -1 && ids[2] >= 0, "DXR tile lookup lost coverage");
            glCopyNamedBufferSubData(batch.hits(), staging, 0, 0, (long) header[3] * IterationRpDxr.HIT_BYTES);
            int[] hit = new int[4];
            glGetNamedBufferSubData(staging, (long) ids[2] * IterationRpDxr.HIT_BYTES, hit);
            require(hit[1] == 10 && Math.abs(Float.intBitsToFloat(hit[0]) - 0.965f) < 0.01f,
                    "Indirect DXR result was not published from the GPU queue");
        } finally {
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 13, 0);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 14, 0);
            glUseProgram(0);
            glDeleteBuffers(new int[]{lookup, staging});
            glDeleteTextures(textures);
            glDeleteProgram(program);
        }
        System.out.println("PASS GL compact ray queue, D3D12 indirect dispatch, sky omission and shared DXR hit");
    }

    private static void benchmarkCompactSubmission(Path cache, long luid) throws Exception {
        int capacity = ((1707 + 3) / 4) * ((1067 + 3) / 4) * 4;
        int activeRays = 16384;
        long bytes = (long) capacity * IterationRpDxr.SEGMENT_BYTES;
        int source = glCreateBuffers();
        int[] timer = {glGenQueries(), glGenQueries()};
        double[][] gpu = new double[3][SAMPLES], cpu = new double[3][SAMPLES];
        try (var dxr = new IterationRpDxr(cache, luid)) {
            dxr.update(10, 1, new float[]{-8, -8, 1, 8, -8, 1, 0, 8, 1},
                    new float[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0});
            dxr.allocateRaySlots(capacity);
            float[] rays = new float[activeRays * 8];
            for (int i = 0; i < activeRays; i++) {
                int index = i * 8;
                rays[index] = (i % 113) * 0.06f - 3.2f;
                rays[index + 1] = (i % 101) * 0.06f - 3.2f;
                rays[index + 6] = 1;
                rays[index + 7] = 12;
            }
            glNamedBufferStorage(source, rays, 0);
            for (int sample = -5; sample < SAMPLES; sample++) {
                for (int order = 0; order < 3; order++) {
                    int variant = Math.floorMod(order + sample, 3);
                    boolean compact = variant == 2;
                    int slot = dxr.availableRaySlot(capacity);
                    require(slot >= 0, "Benchmark requires a retired DXR slot");
                    IterationRpDxr.EmitRays fill = target -> {
                        if (!compact) glClearNamedBufferSubData(target, GL_R32UI, 0, bytes,
                                GL_RED_INTEGER, GL_UNSIGNED_INT, (java.nio.ByteBuffer) null);
                        glCopyNamedBufferSubData(source, target, 0, 0, (long) activeRays * IterationRpDxr.SEGMENT_BYTES);
                        if (compact) glNamedBufferSubData(target, bytes, new int[]{activeRays / 64, 1, 1, activeRays});
                    };
                    glQueryCounter(timer[0], GL_TIMESTAMP);
                    long start = System.nanoTime();
                    if (compact) dxr.traceCompact(slot, capacity, fill);
                    else dxr.traceShared(slot, capacity, fill);
                    long end = System.nanoTime();
                    glQueryCounter(timer[1], GL_TIMESTAMP);
                    long stopGpu = glGetQueryObjectui64(timer[1], GL_QUERY_RESULT);
                    long startGpu = glGetQueryObjectui64(timer[0], GL_QUERY_RESULT);
                    if (sample >= 0) {
                        cpu[variant][sample] = (end - start) * 1e-6;
                        gpu[variant][sample] = (stopGpu - startGpu) * 1e-6;
                    }
                }
            }
            for (int i = 0; i < 3; i++) {
                Arrays.sort(cpu[i]);
                Arrays.sort(gpu[i]);
                int p50 = (SAMPLES - 1) / 2;
                int p95 = (int) Math.ceil(SAMPLES * 0.95) - 1;
                System.out.printf(java.util.Locale.ROOT,
                        "DXR sparse shared batch %s, %,d valid / %,d slots: CPU P50/P95 %.3f/%.3f ms; GPU P50/P95 %.3f/%.3f ms%n",
                        new String[]{"A1 fixed", "A2 fixed", "B indirect"}[i], activeRays, capacity,
                        cpu[i][p50], cpu[i][p95], gpu[i][p50], gpu[i][p95]);
            }
        } finally {
            glDeleteQueries(timer);
            glDeleteBuffers(source);
        }
    }

    private static void checkSharedDxr(Path cache, long luid) throws Exception {
        int rays = glCreateBuffers();
        int staging = glCreateBuffers();
        var input = MemoryUtil.memAlloc(3 * IterationRpDxr.SEGMENT_BYTES).order(ByteOrder.nativeOrder());
        var output = MemoryUtil.memAlloc(3 * IterationRpDxr.HIT_BYTES).order(ByteOrder.nativeOrder());
        try (var dxr = new IterationRpDxr(cache, luid)) {
            float[] triangle = {-2, -2, 0, 2, -2, 0, 0, 2, 0};
            float[] transform = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0};
            dxr.update(4, 1, triangle, transform);
            dxr.allocateRaySlots(3);
            input.asFloatBuffer().put(new float[]{0, 0, -4, 0, 0, 0, 1, 12, 4, 0, -4, 0, 0, 0, 1, 12,
                    0, 0, 0, -1, 0, 0, 0, 0});
            glNamedBufferStorage(rays, input, 0);
            glNamedBufferStorage(staging, output.capacity(), 0);
            for (int step = 0; step < 5; step++) {
                transform[11] = step;
                dxr.update(4, 1, new float[0], transform);
                int hits = dxr.traceShared(3, buffer -> glCopyNamedBufferSubData(rays, buffer, 0, 0, input.capacity()));
                require(hits != 0, "DXR shared slot unavailable");
                glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
                glCopyNamedBufferSubData(hits, staging, 0, 0, output.capacity());
                glGetNamedBufferSubData(staging, 0, output);
                require(Math.abs(output.getFloat(0) - (4 + step)) < 1e-5f && output.getInt(4) == 4,
                        "Shared DXR hit or TLAS transform mismatch at step " + step + ": distance=" + output.getFloat(0)
                                + ", instance=" + output.getInt(4) + ", primitive=" + output.getInt(8) + ", flags=" + output.getInt(12));
                require(output.getInt(IterationRpDxr.HIT_BYTES + 4) == -1, "Miss hit foreign geometry");
                require(output.getInt(2 * IterationRpDxr.HIT_BYTES + 12) == 2, "Ineligible ray was traced");
            }
            dxr.remove(4);
            require(dxr.traceShared(3, ignored -> { throw new AssertionError("Empty DXR scene emitted rays"); }) == 0,
                    "Removed scene still available");
        } finally {
            glDeleteBuffers(rays);
            glDeleteBuffers(staging);
            MemoryUtil.memFree(input);
            MemoryUtil.memFree(output);
        }
        System.out.println("PASS shared DXR buffers, slot reuse, instance update, uncovered rays and empty-scene admission");
    }

    private static void checkTransfer(long luid, boolean reblur) throws Exception {
        boolean specular = true;
        int[] format = {GL_RGBA16F, GL_RGBA16F, GL_R32F, GL_R16F, GL_RGBA16F};
        int[] texture = new int[format.length];
        int program = GpuShaderCompiler.compute("NRD GL/D3D12 transfer fixture",
                Files.readString(Path.of("src/main/resources/assets/createmanaindustry/shaders/dlss/iterationrp_nrd_io.comp")));
        long session = DlssNative.createNrd(luid, WIDTH, HEIGHT, reblur ? 5 : 6);
        try (var slot = new DlssInterop(session, 0, WIDTH, HEIGHT, WIDTH, HEIGHT, true, true)) {
            glCreateTextures(GL_TEXTURE_2D, texture);
            for (int i = 0; i < texture.length; i++) glTextureStorage2D(texture[i], 1, format[i], WIDTH, HEIGHT);
            glClearTexImage(texture[0], 0, GL_RGBA, GL_FLOAT, new float[]{0.8f, 0.4f, 0.2f, 5});
            glClearTexImage(texture[1], 0, GL_RGBA, GL_FLOAT, new float[]{0, 0, 1, 0.4f});
            glClearTexImage(texture[2], 0, GL_RED, GL_FLOAT, new float[]{5});
            glClearTexSubImage(texture[2], 0, 0, 0, 0, WIDTH, HEIGHT / 2, 1, GL_RED, GL_FLOAT, new float[]{0});
            glClearTexImage(texture[3], 0, GL_RED, GL_FLOAT, new float[]{0.5f});
            glClearTexImage(slot.textures[DlssInterop.MOTION], 0, GL_RG, GL_FLOAT, new float[]{0, 0});
            glBindTextureUnit(0, texture[0]);
            glBindTextureUnit(1, texture[1]);
            glBindTextureUnit(2, texture[2]);
            glBindTextureUnit(4, texture[3]);
            glProgramUniform2i(program, glGetUniformLocation(program, "extent"), WIDTH, HEIGHT);
            glProgramUniform1i(program, glGetUniformLocation(program, "specular"), specular ? 1 : 0);
            glProgramUniform1i(program, glGetUniformLocation(program, "reblur"), reblur ? 1 : 0);
            glBindImageTexture(0, slot.textures[DlssInterop.COLOR], 0, false, 0, GL_WRITE_ONLY, GL_RGBA16F);
            glBindImageTexture(1, slot.textures[DlssInterop.NORMAL_ROUGHNESS], 0, false, 0, GL_WRITE_ONLY, GL_RGB10_A2);
            glBindImageTexture(2, slot.textures[DlssInterop.DEPTH], 0, false, 0, GL_WRITE_ONLY, GL_R32F);
            glBindImageTexture(3, texture[4], 0, false, 0, GL_WRITE_ONLY, GL_RGBA16F);
            glUseProgram(program);
            glDispatchCompute((WIDTH + 15) / 16, (HEIGHT + 7) / 8, 1);
            glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL_TEXTURE_UPDATE_BARRIER_BIT);
            float[] depth = new float[1];
            glGetTextureSubImage(slot.textures[DlssInterop.DEPTH], 0, WIDTH / 2, HEIGHT / 4, 0, 1, 1, 1, GL_RED, GL_FLOAT, depth);
            require(depth[0] == 5, "NRD guide lost top-left raster contract");
            glGetTextureSubImage(slot.textures[DlssInterop.DEPTH], 0, WIDTH / 2, 3 * HEIGHT / 4, 0, 1, 1, 1, GL_RED, GL_FLOAT, depth);
            require(depth[0] > 500000, "NRD guide failed to invalidate the empty region");
            var transforms = new float[64];
            new Matrix4f().get(transforms, 0);
            new Matrix4f().get(transforms, 32);
            new Matrix4f().perspective(0.9f, (float) WIDTH / HEIGHT, .05f, 256, true).get(transforms, 16);
            System.arraycopy(transforms, 16, transforms, 48, 16);
            slot.publish(2);
            DlssNative.evaluateNrd(session, 0, 2, 0, 0, 16.67f, true, true, transforms);
            slot.acquire(2);
            glBindTextureUnit(3, slot.textures[DlssInterop.OUTPUT]);
            glProgramUniform1i(program, glGetUniformLocation(program, "publish"), 1);
            glDispatchCompute((WIDTH + 15) / 16, (HEIGHT + 7) / 8, 1);
            glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL_TEXTURE_UPDATE_BARRIER_BIT);
            float[] output = new float[4];
            glGetTextureSubImage(texture[4], 0, WIDTH / 2, 3 * HEIGHT / 4, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, output);
            require(Math.abs(output[0] - .4) < .02 && Math.abs(output[1] - .2) < .02
                    && Math.abs(output[2] - .1) < .02 && output[3] == 1, "NRD changed uniform specular RGB or material weight");
            glGetTextureSubImage(texture[4], 0, WIDTH / 2, HEIGHT / 4, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, output);
            require(output[3] == 0, "NRD output published for a pixel with no guides");
            System.out.printf("PASS %s GL/D3D12 input and RGB publication%n", reblur ? "REBLUR" : "RELAX");
        } finally {
            glUseProgram(0);
            glDeleteTextures(texture);
            DlssNative.destroy(session);
            GpuShaderCompiler.forget(program);
            glDeleteProgram(program);
        }
    }

    private static void checkDxr(Path cache, long luid) throws Exception {
        int pixels = WIDTH * HEIGHT;
        var rays = MemoryUtil.memAlloc(pixels * 32).order(ByteOrder.nativeOrder());
        var hits = MemoryUtil.memAlloc(pixels * 16).order(ByteOrder.nativeOrder());
        try (var trace = new IterationRpDxr(cache, luid)) {
            float[] shape = {-1, -1, 0, 1, -1, 0, 0, 1, 0};
            float[] near = transform(0, 0, 3), far = transform(0, 0, 7);
            trace.update(20, 1, shape, near);
            trace.update(10, 1, shape, far);
            for (int y = 0; y < HEIGHT; y++) for (int x = 0; x < WIDTH; x++) {
                rays.putFloat((x + .31f) * 3 / WIDTH - 1.5f).putFloat((y + .41f) * 3 / HEIGHT - 1.5f)
                        .putFloat(0).putFloat(.001f).putFloat(0).putFloat(0).putFloat(1).putFloat(12);
            }
            rays.flip();
            var readings = new double[6];
            double[] stableA = new double[SAMPLES], stableB = new double[SAMPLES], moved = new double[SAMPLES];
            double[] submitted = new double[SAMPLES];
            long peak = 0;
            for (int frame = 0; frame < SAMPLES + 4; frame++) {
                trace.update(20, 1, new float[0], near);
                trace.trace(rays, hits, pixels, readings);
                assertHits(hits, rays, pixels, 20, 3);
                if (frame >= 4) stableA[frame - 4] = readings[1];
                trace.trace(rays, hits, pixels, readings);
                if (frame >= 4) stableB[frame - 4] = readings[1];
                long start = System.nanoTime();
                trace.update(20, 1, new float[0], transform(3, 0, 3));
                trace.trace(rays, hits, pixels, readings);
                if (frame >= 4) {
                    moved[frame - 4] = readings[0] + readings[1];
                    submitted[frame - 4] = (System.nanoTime() - start) * 1e-6;
                }
                assertHits(hits, rays, pixels, 10, 7);
                peak = Math.max(peak, (long) readings[2]);
            }
            trace.update(10, 2, shape, transform(0, 0, 5));
            trace.remove(20);
            trace.trace(rays, hits, pixels, readings);
            assertHits(hits, rays, pixels, 10, 5);
            trace.remove(10);
            trace.trace(rays, hits, pixels, readings);
            for (int i = 0; i < pixels; i++) require(hits.getInt(i * 16 + 4) == -1, "Stale DXR instance after removal");
            summary("DXR stable A/A first", stableA);
            summary("DXR stable A/A second", stableB);
            summary("DXR TLAS update and trace GPU", moved);
            summary("DXR TLAS update and trace CPU including readback", submitted);
            System.out.printf("PASS DXR %d rays per batch, observed process local memory peak %.2f MiB%n", pixels, peak / 1048576.0);
        } finally {
            MemoryUtil.memFree(hits);
            MemoryUtil.memFree(rays);
        }
    }

    private static void checkCompaction(Path cache, long luid) throws Exception {
        int count = WIDTH * HEIGHT;
        var rays = MemoryUtil.memAlloc(count * 32).order(ByteOrder.nativeOrder());
        var stockHits = MemoryUtil.memAlloc(count * 16).order(ByteOrder.nativeOrder());
        var compactHits = MemoryUtil.memAlloc(count * 16).order(ByteOrder.nativeOrder());
        try (var stock = new IterationRpDxr(cache, luid); var compact = new IterationRpDxr(cache, luid, true)) {
            float[] vertices = new float[64 * 64 * 9];
            int vertex = 0;
            for (int z = 0; z < 64; z++) for (int x = 0; x < 64; x++) {
                float[] triangle = {x, z, 0, x + .95f, z, 0, x, z + .95f, 0};
                System.arraycopy(triangle, 0, vertices, vertex, triangle.length);
                vertex += triangle.length;
            }
            for (int i = 0; i < count; i++)
                rays.putFloat(i % 128 * .5f + .10f).putFloat(i / 128 % 128 * .5f + .17f)
                        .putFloat(0).putFloat(.001f).putFloat(0).putFloat(0).putFloat(1).putFloat(12);
            rays.flip();
            var baseline = new double[6];
            var measured = new double[6];
            double[] stableStock = new double[SAMPLES], stableCompacted = new double[SAMPLES];
            double[] compactBuild = new double[SAMPLES], nativeBuild = new double[SAMPLES];
            double[] compactCopy = new double[SAMPLES];
            double saved = 0;
            for (int frame = 0; frame < SAMPLES + 4; frame++) {
                for (int arm = 0; arm < 2; arm++) {
                    boolean compacted = (frame & 1) == arm;
                    var backend = compacted ? compact : stock;
                    var hits = compacted ? compactHits : stockHits;
                    var readings = compacted ? measured : baseline;
                    backend.update(1, frame, vertices, transform(0, 0, 4));
                    backend.trace(rays, hits, count, readings);
                    if (frame >= 4) (compacted ? compactBuild : nativeBuild)[frame - 4] = readings[0];
                    backend.trace(rays, hits, count, readings);
                    if (compacted) {
                        saved = Math.max(saved, readings[3]);
                        if (frame >= 4) compactCopy[frame - 4] = readings[0];
                    }
                    backend.trace(rays, hits, count, readings);
                    if (frame >= 4) (compacted ? stableCompacted : stableStock)[frame - 4] = readings[1];
                }
                require(stockHits.equals(compactHits), "Compacted BLAS differs from original DXR intersection");
            }
            summary("DXR initial BLAS/TLAS without compaction", nativeBuild);
            summary("DXR initial BLAS/TLAS with size query", compactBuild);
            summary("DXR compact copy and TLAS publication", compactCopy);
            summary("DXR traversal without compaction", stableStock);
            summary("DXR traversal after compaction", stableCompacted);
            System.out.printf("PASS DXR compaction. Logical size %.0f → %.0f bytes, allocation %.0f → %.0f bytes, compact copy reclaimed %.0f bytes%n",
                    baseline[4], measured[4], baseline[5], measured[5], saved);
        } finally {
            MemoryUtil.memFree(compactHits);
            MemoryUtil.memFree(stockHits);
            MemoryUtil.memFree(rays);
        }
    }

    private static float[] transform(float x, float y, float z) {
        return new float[]{1, 0, 0, x, 0, 1, 0, y, 0, 0, 1, z};
    }

    private static void assertHits(java.nio.ByteBuffer hits, java.nio.ByteBuffer rays, int count, int id, float distance) {
        for (int i = 0; i < count; i++) {
            float x = rays.getFloat(i * 32), y = rays.getFloat(i * 32 + 4);
            boolean hit = y > -1 && y < 1 - 2 * Math.abs(x);
            require(hits.getInt(i * 16 + 4) == (hit ? id : -1), "DXR instance or miss disagrees with the analytical triangle");
            require(hits.getFloat(i * 16) == (hit ? distance : 12), "DXR distance disagrees with the analytical triangle");
            if (hit) require(hits.getInt(i * 16 + 8) == 0, "DXR triangle index disagrees with chunk geometry");
        }
    }

    private static void checkNrd(Path cache, long luid, int algorithm) throws Exception {
        String name = new String[]{"REBLUR combined", "RELAX combined", "SIGMA", "REBLUR diffuse",
                "RELAX diffuse", "REBLUR specular", "RELAX specular"}[algorithm];
        long handle = DlssNative.createNrd(luid, WIDTH, HEIGHT, algorithm);
        var slot = new DlssInterop[DlssNative.SLOTS];
        try {
            for (int i = 0; i < slot.length; i++) slot[i] = new DlssInterop(handle, i, WIDTH, HEIGHT, WIDTH, HEIGHT, true, true);
            var projection = new Matrix4f().perspective(0.9f, (float) WIDTH / HEIGHT, .05f, 256, true);
            var matrices = new float[64];
            new Matrix4f().get(matrices, 0);
            projection.get(matrices, 16);
            new Matrix4f().get(matrices, 32);
            projection.get(matrices, 48);
            var random = new Random(137);
            var times = new double[SAMPLES];
            double sumInput = 0, sumOutput = 0;
            for (int frame = 0; frame < times.length + 8; frame++) {
                int index = frame % slot.length;
                var target = slot[index];
                require(DlssNative.available(handle, index), "NRD slot still active after readback");
                fillNrd(target.textures, algorithm, random);
                int token = frame + 2;
                target.publish(token);
                DlssNative.evaluateNrd(handle, index, token, 0, 0, 16.67f, frame == 0 || frame == 6, true, matrices);
                target.acquire(token);
                int plane = algorithm == 2 ? DlssInterop.DEPTH_OF_FIELD : DlssInterop.OUTPUT;
                var result = new float[4];
                glGetTextureSubImage(target.textures[plane], 0, WIDTH / 4, HEIGHT / 2, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, result);
                require(Float.isFinite(result[0]), name + " produced non-finite output");
                if (algorithm == 2) {
                    float occluded = result[0];
                    glGetTextureSubImage(target.textures[plane], 0, 3 * WIDTH / 4, HEIGHT / 2, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, result);
                    require(occluded < .25 && result[0] > .75, "SIGMA lost the lit and occluded regions");
                }
                if (frame >= 8) {
                    times[frame - 8] = DlssNative.pollGpuTime(handle, index);
                    if (algorithm != 2) {
                        var input = new float[4];
                        glGetTextureSubImage(target.textures[DlssInterop.COLOR], 0, WIDTH / 4, HEIGHT / 2,
                                0, 1, 1, 1, GL_RGBA, GL_FLOAT, input);
                        sumInput += Math.pow(red(input, algorithm) - 1.0, 2);
                        sumOutput += Math.pow(red(result, algorithm) - 1.0, 2);
                    }
                }
                if (algorithm == 4 && frame == times.length + 7)
                    saveComparison(cache, target.textures[DlssInterop.COLOR], target.textures[plane]);
            }
            if (algorithm != 2) {
                require(sumOutput < sumInput, name + " did not reduce the stationary sample error");
                System.out.printf("%s synthetic radiance RMSE %.4f → %.4f%n", name, Math.sqrt(sumInput / SAMPLES), Math.sqrt(sumOutput / SAMPLES));
            }
            summary("PASS " + name + " GPU", times);
        } finally {
            DlssNative.destroy(handle);
            for (var entry : slot) if (entry != null) entry.close();
        }
    }

    private static void saveComparison(Path cache, int input, int output) throws Exception {
        var image = new BufferedImage(WIDTH * 2, HEIGHT, BufferedImage.TYPE_INT_RGB);
        var radiance = new float[WIDTH * HEIGHT * 4];
        for (int panel = 0; panel < 2; panel++) {
            glGetTextureImage(panel == 0 ? input : output, 0, GL_RGBA, GL_FLOAT, radiance);
            for (int y = 0; y < HEIGHT; y++) for (int x = 0; x < WIDTH; x++) {
                float value = Math.max(0.0f, radiance[(x + y * WIDTH) * 4]);
                int gray = (int) Math.round(255 * Math.pow(value / (1.0 + value), 1.0 / 2.2));
                image.setRGB(x + panel * WIDTH, y, (gray << 16) | (gray << 8) | gray);
            }
        }
        ImageIO.write(image, "PNG", cache.resolve("nrd-diffuse-same-frame.png").toFile());
    }

    private static float red(float[] color, int algorithm) {
        return reblur(algorithm) ? color[0] - color[2] + color[1] : color[0];
    }

    private static boolean reblur(int algorithm) { return algorithm == 0 || algorithm == 3 || algorithm == 5; }

    private static void fillNrd(int[] textures, int algorithm, Random random) {
        glClearTexImage(textures[DlssInterop.DEPTH], 0, GL_RED, GL_FLOAT, new float[]{5});
        glClearTexImage(textures[DlssInterop.MOTION], 0, GL_RG, GL_FLOAT, new float[]{0, 0});
        // NRD's octahedral encoding of world normal (0, 0, 1), roughness .5, and material class 0.
        glClearTexImage(textures[DlssInterop.NORMAL_ROUGHNESS], 0, GL_RGBA, GL_FLOAT, new float[]{.5f, .5f, .75f, 0});
        if (algorithm == 2) {
            glClearTexImage(textures[DlssInterop.SPECULAR_HIT_DISTANCE], 0, GL_RED, GL_FLOAT, new float[]{65504});
            glClearTexSubImage(textures[DlssInterop.SPECULAR_HIT_DISTANCE], 0, 0, 0, 0, WIDTH / 2, HEIGHT, 1,
                    GL_RED, GL_FLOAT, new float[]{.25f}); // 5 m blocker, tan(light angular radius) = .1
            return;
        }
        var noisy = new float[WIDTH * HEIGHT * 4];
        for (int i = 0; i < noisy.length; i += 4) {
            float value = .4f + random.nextFloat() * 1.2f;
            noisy[i] = value;
            noisy[i + 1] = reblur(algorithm) ? 0 : value;
            noisy[i + 2] = reblur(algorithm) ? 0 : value;
            noisy[i + 3] = reblur(algorithm) ? 0.3f : 5.0f;
        }
        glTextureSubImage2D(textures[DlssInterop.COLOR], 0, 0, 0, WIDTH, HEIGHT, GL_RGBA, GL_FLOAT, noisy);
        glTextureSubImage2D(textures[DlssInterop.DIFFUSE_ALBEDO], 0, 0, 0, WIDTH, HEIGHT, GL_RGBA, GL_FLOAT, noisy);
    }

    private static void summary(String stage, double[] raw) {
        Arrays.sort(raw);
        require(raw[0] >= 0 && raw[raw.length - 1] > 0, "Missing timestamps: " + stage);
        System.out.printf("%s: P50 %.4f ms, P95 %.4f ms%n", stage,
                raw[(raw.length - 1) / 2], raw[(int) Math.ceil(raw.length * 0.95) - 1]);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
