package com.iridium126.createmanaindustry.client.dlss;

import com.iridium126.createmanaindustry.client.particles.engine.ParticleFrameStages;
import com.iridium126.createmanaindustry.client.particles.engine.spatial.StormGpuDevices;
import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderResources;
import com.iridium126.createmanaindustry.client.render.shaderpack.IterationRpRtxContract;
import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackSession;
import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackSession.DxrResult;
import com.iridium126.createmanaindustry.mixin.iris.DlssIrisAccess;
import com.iridium126.createmanaindustry.mixin.iris.NativeSkyPipelineAccess;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.irisshaders.iris.gl.image.GlImage;
import org.lwjgl.system.MemoryStack;
import static org.lwjgl.opengl.GL45.*;

/** The DDA supplies the first eligible opaque interval, then continues with the pack's own shading. */
public final class IterationRpTrace implements AutoCloseable {
    private static final int RAYS = IterationRpRtxContract.DXR_RAYS_BINDING, HITS = IterationRpRtxContract.DXR_HITS_BINDING;
    private static final int COVERAGE = IterationRpRtxContract.DXR_COVERAGE_BINDING, SECTIONS = 75, WORDS = 4 + 130 * SECTIONS;
    private final ShaderPackSession pack;
    private final ClientLevel level;
    private final int width, height, count;
    private final IterationRpDxr device;
    private final IterationRpTraceTerrain terrain;
    private final Map<DlssIrisAccess.Pass, Uniforms> uniforms = new HashMap<>();
    private final GlImage voxels;
    private int coverage, certification, cameraBlock;
    private boolean failed, certified;
    private long coverageVersion = -1;

    private record Uniforms(int program, int mode, int extent, int anchor) {}

    private record Binding(int buffer, long start, long bytes) {
        static Binding get(int binding) {
            return new Binding(glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, binding),
                    glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START, binding), glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE, binding));
        }
        void restore(int binding) {
            if (buffer == 0 || bytes == 0) glBindBufferBase(GL_SHADER_STORAGE_BUFFER, binding, buffer);
            else glBindBufferRange(GL_SHADER_STORAGE_BUFFER, binding, buffer, start, bytes);
        }
    }

    public IterationRpTrace(Minecraft client, NativeSkyPipelineAccess iris, ShaderPackSession pack, int width, int height) throws IOException {
        this.pack = pack;
        this.level = client.level;
        this.width = width;
        this.height = height;
        count = Math.multiplyExact(width, height);
        voxels = iris.cmi$images().stream().filter(image -> "voxelData3D".equals(image.getSamplerName())).findFirst()
                .orElseThrow(() -> new IllegalStateException("IterationRP current voxel image unavailable"));
        var adapter = StormGpuDevices.renderAdapter();
        if (adapter.luid() == 0 || adapter.nodes() != 1) throw new IllegalStateException("NVIDIA D3D12 adapter differs from the OpenGL context");
        device = new IterationRpDxr(client.gameDirectory.toPath(), adapter.luid());
        try {
            certification = GpuShaderCompiler.compute("IterationRP DXR voxel coverage",
                    GpuShaderResources.loader(CreateManaIndustry.MODID, "shaders/dlss/").apply("iterationrp_dxr_coverage.comp"));
            cameraBlock = glGetUniformLocation(certification, "cameraBlock");
            coverage = glCreateBuffers();
            glNamedBufferStorage(coverage, (long) WORDS * Integer.BYTES, GL_DYNAMIC_STORAGE_BIT);
            device.allocateRaySlots(count);
            terrain = new IterationRpTraceTerrain(level, device);
        } catch (RuntimeException | LinkageError failure) {
            releaseGl();
            device.close();
            throw failure;
        }
    }

    public boolean matches(ShaderPackSession session, ClientLevel level, int w, int h) {
        return pack == session && this.level == level && width == w && height == h;
    }

    public void begin() {
        certified = false;
        if (failed) return;
        try (var timing = ParticleFrameStages.begin("iterationrp.dxr.chunk_updates")) {
            terrain.prepare(Minecraft.getInstance().gameRenderer.getMainCamera().getPosition());
        } catch (RuntimeException | LinkageError failure) {
            reject(failure);
        }
    }

    private static Uniforms uniforms(DlssIrisAccess.Pass stage) {
        if (stage.cmi$program() == null) return new Uniforms(0, -1, -1, -1);
        int program = stage.cmi$program().getProgramId();
        return new Uniforms(program, glGetUniformLocation(program, IterationRpRtxContract.DXR_MODE),
                glGetUniformLocation(program, "cmi_DxrExtent"), glGetUniformLocation(program, "cmi_DxrAnchor"));
    }

    public void draw(DlssIrisAccess.Pass stage, Runnable collect, Runnable shaded) {
        boolean diffuse = "composite5".equals(stage.cmi$name());
        if (failed || !(diffuse || "composite42".equals(stage.cmi$name()))) {
            shaded.run();
            return;
        }
        if (!terrain.hasGeometry()) {
            pack.dxrResult(diffuse, DxrResult.NO_MESH);
            shaded.run();
            return;
        }
        if (stage.cmi$viewport().scale() != 1 || stage.cmi$viewport().viewportX() != 0 || stage.cmi$viewport().viewportY() != 0
                || stage.cmi$viewWidth() != width || stage.cmi$viewHeight() != height) {
            pack.dxrResult(diffuse, DxrResult.RASTER);
            shaded.run();
            return;
        }
        var code = uniforms.computeIfAbsent(stage, IterationRpTrace::uniforms);
        if (code.mode < 0 || code.extent < 0 || code.anchor < 0) {
            pack.dxrResult(diffuse, DxrResult.NO_PROGRAM);
            shaded.run();
            return;
        }
        int slot;
        try {
            slot = device.availableRaySlot(count);
        } catch (RuntimeException | LinkageError failure) {
            reject(failure);
            shaded.run();
            return;
        }
        if (slot < 0) {
            // Do not scan the voxel image or save GL bindings when this stage must use DDA.
            pack.dxrResult(diffuse, DxrResult.BUSY);
            shaded.run();
            return;
        }
        var input = Binding.get(RAYS);
        var output = Binding.get(HITS);
        var sectionBinding = Binding.get(COVERAGE);
        int generic = glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
        int hits = 0;
        try (var timing = ParticleFrameStages.active() ? ParticleFrameStages.begin("iterationrp.dxr." + stage.cmi$name()) : null) {
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, COVERAGE, coverage);
            if (!certified) certify();
            glProgramUniform2i(code.program, code.extent, width, height);
            glProgramUniform3i(code.program, code.anchor, terrain.x(), terrain.y(), terrain.z());
            hits = device.traceShared(slot, count, rays -> {
                // A cleared ray has zero length. The DXR kernel publishes a miss without tracing it.
                glClearNamedBufferData(rays, GL_R32UI, GL_RED_INTEGER, GL_UNSIGNED_INT, (ByteBuffer) null);
                glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT | GL_BUFFER_UPDATE_BARRIER_BIT);
                glBindBufferBase(GL_SHADER_STORAGE_BUFFER, RAYS, rays);
                glProgramUniform1i(code.program, code.mode, 1);
                try { collect.run(); } finally { glProgramUniform1i(code.program, code.mode, 0); }
            });
        } catch (RuntimeException | LinkageError failure) {
            reject(failure);
        }
        try {
            if (hits != 0) {
                glBindBufferBase(GL_SHADER_STORAGE_BUFFER, HITS, hits);
                glProgramUniform1i(code.program, code.mode, 2);
                pack.dxrResult(diffuse, DxrResult.SUBMITTED);
            }
            shaded.run();
        } finally {
            glProgramUniform1i(code.program, code.mode, 0);
            input.restore(RAYS);
            output.restore(HITS);
            sectionBinding.restore(COVERAGE);
            glBindBuffer(GL_SHADER_STORAGE_BUFFER, generic);
        }
    }

    private void certify() {
        try (var timing = ParticleFrameStages.begin("iterationrp.dxr.voxel_coverage")) {
            long version = terrain.version();
            if (version != coverageVersion) {
                try (var stack = MemoryStack.stackPush()) {
                    var rows = stack.mallocInt(WORDS);
                    terrain.coverage(rows);
                    glNamedBufferSubData(coverage, 0, rows);
                }
                coverageVersion = version;
            }
            int oldProgram = glGetInteger(GL_CURRENT_PROGRAM), active = glGetInteger(GL_ACTIVE_TEXTURE);
            glActiveTexture(GL_TEXTURE0);
            int texture = glGetInteger(GL_TEXTURE_BINDING_3D), sampler = glGetIntegeri(GL_SAMPLER_BINDING, 0);
            try {
                glBindTexture(GL_TEXTURE_3D, voxels.getId());
                glBindSampler(0, 0);
                glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT | GL_TEXTURE_FETCH_BARRIER_BIT | GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
                glProgramUniform3i(certification, cameraBlock, terrain.cameraX(), terrain.cameraY(), terrain.cameraZ());
                glUseProgram(certification);
                glDispatchCompute(SECTIONS, 1, 1);
                glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
                certified = true;
            } finally {
                glUseProgram(oldProgram);
                glBindTexture(GL_TEXTURE_3D, texture);
                glBindSampler(0, sampler);
                glActiveTexture(active);
            }
        }
    }

    private void reject(Throwable failure) {
        failed = true;
        pack.rayStatus("native voxel tracing: " + failure.getMessage());
        terrain.close();
        releaseGl();
        device.close();
    }

    @Override public void close() {
        terrain.close();
        releaseGl();
        device.close();
    }

    private void releaseGl() {
        if (coverage != 0) glDeleteBuffers(coverage);
        if (certification != 0) {
            GpuShaderCompiler.forget(certification);
            glDeleteProgram(certification);
        }
        coverage = certification = 0;
    }
}
