package com.iridium126.createmanaindustry.client.render.scene;

import com.iridium126.createmanaindustry.client.gpu.shader.GpuPrograms;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import org.lwjgl.system.MemoryStack;

import static org.lwjgl.opengl.GL45.*;

/** Evaluates the viewport's Voxy jitter using the rasterizer's uniforms and GLSL. */
public final class VoxyJitter implements AutoCloseable {
    private final int program, value;

    public VoxyJitter(String source) {
        program = GpuShaderCompiler.compute("Voxy raster jitter", "#version 450 core\n" + source + """
                layout(local_size_x=1) in;
                layout(std430,binding=0) writeonly buffer RasterJitter { vec2 offset; };
                void main() { offset = cmiVoxyOffset(); }
                """);
        value = glCreateBuffers();
        glNamedBufferStorage(value, 8, 0);
    }

    public int capture(Runnable bindUniforms) {
        int previous = glGetInteger(GL_CURRENT_PROGRAM);
        long ubo = glGetIntegeri(GL_UNIFORM_BUFFER_BINDING, 0);
        int ssbo = glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, 0);
        long uboStart = glGetInteger64i(GL_UNIFORM_BUFFER_START, 0), uboSize = glGetInteger64i(GL_UNIFORM_BUFFER_SIZE, 0);
        long ssboStart = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START, 0), ssboSize = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE, 0);
        int uniform = glGetInteger(GL_UNIFORM_BUFFER_BINDING);
        try (var stack = MemoryStack.stackPush()) {
            bindUniforms.run();
            glBindBuffersBase(GL_SHADER_STORAGE_BUFFER, 0, stack.ints(value));
            glUseProgram(program);
            glDispatchCompute(1, 1, 1);
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
            return value;
        } finally {
            try (var stack = MemoryStack.stackPush()) {
                if (ubo != 0 && uboSize > 0) glBindBuffersRange(GL_UNIFORM_BUFFER, 0, stack.ints((int) ubo), stack.pointers(uboStart), stack.pointers(uboSize));
                else glBindBuffersBase(GL_UNIFORM_BUFFER, 0, stack.ints((int) ubo));
                if (ssbo != 0 && ssboSize > 0) glBindBuffersRange(GL_SHADER_STORAGE_BUFFER, 0, stack.ints(ssbo), stack.pointers(ssboStart), stack.pointers(ssboSize));
                else glBindBuffersBase(GL_SHADER_STORAGE_BUFFER, 0, stack.ints(ssbo));
            }
            glBindBuffer(GL_UNIFORM_BUFFER, uniform);
            glUseProgram(previous);
        }
    }

    public static Binding bind(int value) {
        if (value == 0) return null;
        int previous = glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, 2);
        long offset = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START, 2);
        long size = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE, 2);
        try (var stack = MemoryStack.stackPush()) {
            glBindBuffersBase(GL_SHADER_STORAGE_BUFFER, 2, stack.ints(value));
        }
        return new Binding(previous, offset, size);
    }

    public record Binding(int buffer, long offset, long size) implements AutoCloseable {
        @Override
        public void close() {
            try (var stack = MemoryStack.stackPush()) {
                if (buffer != 0 && size > 0) glBindBuffersRange(GL_SHADER_STORAGE_BUFFER, 2,
                        stack.ints(buffer), stack.pointers(offset), stack.pointers(size));
                else glBindBuffersBase(GL_SHADER_STORAGE_BUFFER, 2, stack.ints(buffer));
            }
        }
    }

    @Override
    public void close() {
        GpuPrograms.delete(program);
        glDeleteBuffers(value);
    }
}
