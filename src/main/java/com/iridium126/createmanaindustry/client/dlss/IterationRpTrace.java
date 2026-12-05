package com.iridium126.createmanaindustry.client.dlss;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderResources;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleFrameStages;
import com.iridium126.createmanaindustry.client.particles.engine.spatial.StormGpuDevices;
import com.iridium126.createmanaindustry.client.render.shaderpack.IterationRpRtxContract;
import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackSession;
import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackSession.DxrResult;
import com.iridium126.createmanaindustry.mixin.iris.DlssIrisAccess;
import com.iridium126.createmanaindustry.mixin.iris.NativeSkyPipelineAccess;
import java.io.IOException;
import java.util.IdentityHashMap;
import java.util.Map;
import net.irisshaders.iris.targets.RenderTargets;
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import net.irisshaders.iris.uniforms.CelestialUniforms;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryStack;
import static org.lwjgl.opengl.GL45.*;

/** Issues one compact batch for the main view before the pack consumes indirect lighting. */
public final class IterationRpTrace implements AutoCloseable {
    private static final int LOOKUP = IterationRpRtxContract.DXR_LOOKUP_BINDING, RAYS = IterationRpRtxContract.DXR_RAYS_BINDING;
    private static final int HITS = IterationRpRtxContract.DXR_HITS_BINDING;
    private static final int STRIDE = 4;
    private final ShaderPackSession pack;
    private final ClientLevel level;
    private final RenderTargets targets;
    private final int width, height, tilesX, tilesY, count;
    private final IterationRpDxr device;
    private final IterationRpTraceTerrain terrain;
    private final Map<DlssIrisAccess.Pass, Uniforms> uniforms = new IdentityHashMap<>();
    private final CelestialUniforms celestial = new CelestialUniforms(0);
    private int lookup, producer;
    private int inverseProjection, inverseView, camera, lightDirection, frame;
    private boolean failed, prepared;
    private IterationRpDxr.Batch batch;

    private record Uniforms(int program, int mode, int tileSize, int anchor) {}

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
        level = client.level;
        targets = iris.cmi$targets();
        this.width = width;
        this.height = height;
        tilesX = (width + STRIDE - 1) / STRIDE;
        tilesY = (height + STRIDE - 1) / STRIDE;
        count = Math.multiplyExact(Math.multiplyExact(tilesX, tilesY), 4);
        var adapter = StormGpuDevices.renderAdapter();
        if (adapter.luid() == 0 || adapter.nodes() != 1) throw new IllegalStateException("OpenGL and D3D12 adapters differ");
        device = new IterationRpDxr(client.gameDirectory.toPath(), adapter.luid());
        try {
            producer = GpuShaderCompiler.compute("IterationRP DXR compact rays",
                    GpuShaderResources.loader(CreateManaIndustry.MODID, "shaders/dlss/").apply("iterationrp_dxr_rays.comp"));
            glProgramUniform2i(producer, glGetUniformLocation(producer, "extent"), width, height);
            glProgramUniform2i(producer, glGetUniformLocation(producer, "tileExtent"), tilesX, tilesY);
            glProgramUniform1i(producer, glGetUniformLocation(producer, "stride"), STRIDE);
            glProgramUniform1i(producer, glGetUniformLocation(producer, "header"), count * 8);
            inverseProjection = glGetUniformLocation(producer, "inverseProjection");
            inverseView = glGetUniformLocation(producer, "inverseView");
            camera = glGetUniformLocation(producer, "camera");
            lightDirection = glGetUniformLocation(producer, "lightDirection");
            frame = glGetUniformLocation(producer, "frame");
            lookup = glCreateBuffers();
            glNamedBufferStorage(lookup, (long) tilesX * tilesY * Integer.BYTES * 4, 0);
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

    public boolean active() { return !failed; }

    public void begin() {
        prepared = false;
        batch = null;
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
                glGetUniformLocation(program, "cmi_DxrTiles"), glGetUniformLocation(program, "cmi_DxrAnchor"));
    }

    public void draw(DlssIrisAccess.Pass stage, Runnable shaded) {
        if (RtxFrame.discarded()) return;
        if (failed) {
            shaded.run();
            return;
        }
        var code = uniforms.computeIfAbsent(stage, IterationRpTrace::uniforms);
        if (code.mode < 0) {
            shaded.run();
            return;
        }
        var oldLookup = Binding.get(LOOKUP);
        var oldRays = Binding.get(RAYS);
        var oldHits = Binding.get(HITS);
        int oldSsbo = glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
        try {
            if (!prepared && !prepare(stage)) return;
            if (batch != null) {
                glBindBufferBase(GL_SHADER_STORAGE_BUFFER, LOOKUP, lookup);
                glBindBufferBase(GL_SHADER_STORAGE_BUFFER, RAYS, batch.rays());
                glBindBufferBase(GL_SHADER_STORAGE_BUFFER, HITS, batch.hits());
                glProgramUniform2i(code.program, code.tileSize, tilesX, STRIDE);
                glProgramUniform3i(code.program, code.anchor, terrain.x(), terrain.y(), terrain.z());
            }
            glProgramUniform1i(code.program, code.mode, batch == null ? 1 : 2);
            shaded.run();
        } finally {
            glProgramUniform1i(code.program, code.mode, 0);
            oldLookup.restore(LOOKUP);
            oldRays.restore(RAYS);
            oldHits.restore(HITS);
            glBindBuffer(GL_SHADER_STORAGE_BUFFER, oldSsbo);
        }
    }

    private boolean prepare(DlssIrisAccess.Pass stage) {
        prepared = true;
        if (!terrain.hasGeometry()) {
            pack.dxrResult(DxrResult.NO_MESH);
            return true;
        }
        try (var timing = ParticleFrameStages.begin("iterationrp.dxr.compact_batch")) {
            int slot = device.availableRaySlot(count);
            if (slot < 0) throw new IllegalStateException("No available DXR shared slot");
            batch = device.traceCompact(slot, count, rays -> emit(stage, rays));
            pack.dxrResult(DxrResult.SUBMITTED);
            return true;
        } catch (RuntimeException | LinkageError failure) {
            reject(failure);
            return false;
        }
    }

    private void emit(DlssIrisAccess.Pass stage, int rays) {
        var inputs = com.iridium126.createmanaindustry.client.render.scene.WorldFrameInputs.INSTANCE;
        var solid = inputs.irisSolid();
        var complete = inputs.irisComplete();
        int[] textures = {solid == null ? targets.getDepthTextureNoTranslucents().getTextureId() : solid.texture(),
                complete == null ? targets.getDepthTexture() : complete.texture(),
                texture(stage, 2), texture(stage, 4)};
        int oldProgram = glGetInteger(GL_CURRENT_PROGRAM);
        int oldActive = glGetInteger(GL_ACTIVE_TEXTURE);
        try (var stack = MemoryStack.stackPush()) {
            var bindings = stack.mallocInt(textures.length * 2);
            for (int i = 0; i < textures.length; i++) {
                glActiveTexture(GL_TEXTURE0 + i);
                bindings.put(glGetInteger(GL_TEXTURE_BINDING_2D)).put(glGetInteger(GL_SAMPLER_BINDING));
                glBindTexture(GL_TEXTURE_2D, textures[i]);
                glBindSampler(i, 0);
            }
            try {
                var state = CapturedRenderingState.INSTANCE;
                var pos = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
                var sun = celestial.getShadowLightPositionInWorldSpace();
                var direction = new Vector3f(sun.x, sun.y, sun.z).normalize();
                glProgramUniformMatrix4fv(producer, inverseProjection, false,
                        new Matrix4f(state.getGbufferProjection()).invert().get(stack.mallocFloat(16)));
                glProgramUniformMatrix4fv(producer, inverseView, false,
                        new Matrix4f(state.getGbufferModelView()).invert().get(stack.mallocFloat(16)));
                glProgramUniform3f(producer, camera, (float)(pos.x - terrain.x()), (float)(pos.y - terrain.y()), (float)(pos.z - terrain.z()));
                glProgramUniform3f(producer, lightDirection, direction.x, direction.y, direction.z);
                glProgramUniform1ui(producer, frame, net.irisshaders.iris.uniforms.SystemTimeUniforms.COUNTER.getAsInt());
                glBindBufferBase(GL_SHADER_STORAGE_BUFFER, LOOKUP, lookup);
                glBindBufferBase(GL_SHADER_STORAGE_BUFFER, RAYS, rays);
                glMemoryBarrier(GL_FRAMEBUFFER_BARRIER_BIT | GL_BUFFER_UPDATE_BARRIER_BIT | GL_TEXTURE_FETCH_BARRIER_BIT);
                glUseProgram(producer);
                glDispatchCompute((tilesX + 7) / 8, (tilesY + 7) / 8, 1);
            } finally {
                bindings.flip();
                for (int i = 0; i < textures.length; i++) {
                    glActiveTexture(GL_TEXTURE0 + i);
                    glBindTexture(GL_TEXTURE_2D, bindings.get());
                    glBindSampler(i, bindings.get());
                }
                glActiveTexture(oldActive);
                glUseProgram(oldProgram);
            }
        }
    }

    private int texture(DlssIrisAccess.Pass stage, int index) {
        var target = targets.get(index);
        if (target == null || target.getWidth() != width || target.getHeight() != height)
            throw new IllegalStateException("DXR G-buffer attachment " + index + " does not match the active raster");
        return stage.cmi$flipped().contains(index) ? target.getAltTexture() : target.getMainTexture();
    }

    private void reject(Throwable failure) {
        failed = true;
        pack.rayStatus("frame discarded; native next: " + failure.getMessage());
        RtxFrame.fail("DXR", width, height, "native geometric tracing", failure);
    }

    @Override
    public void close() {
        terrain.close();
        releaseGl();
        device.close();
    }

    private void releaseGl() {
        if (lookup != 0) glDeleteBuffers(lookup);
        if (producer != 0) {
            GpuShaderCompiler.forget(producer);
            glDeleteProgram(producer);
        }
        lookup = producer = 0;
    }
}
