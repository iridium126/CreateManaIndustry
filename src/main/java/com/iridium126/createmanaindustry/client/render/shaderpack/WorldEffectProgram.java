package com.iridium126.createmanaindustry.client.render.shaderpack;

import com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms;
import java.util.HashMap;
import java.util.Map;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL41;

/** Typed uniforms for programs owned by the world-effect renderer. */
public final class WorldEffectProgram implements AutoCloseable {
    private final int id;
    private final Map<String, Uniform> uniforms = new HashMap<>();

    WorldEffectProgram(int id) { this.id = id; }
    int id() { return id; }

    public static void setExposureRange(int program, float minimum, float maximum) {
        int location = GpuUniforms.loc(program, "ExposureRange");
        if (location >= 0) GpuUniforms.uniform2f(program, location, minimum, maximum);
    }

    public Uniform getUniform(String name) {
        Uniform uniform = uniforms.computeIfAbsent(name, key -> new Uniform(GpuUniforms.loc(id, key)));
        return uniform.location >= 0 ? uniform : null;
    }

    public final class Uniform {
        private final int location;
        private Uniform(int location) { this.location = location; }

        public void setInt(int value) { GpuUniforms.uniform1i(id, location, value); }
        public void setFloat(float value) { GpuUniforms.uniform1f(id, location, value); }
        public void setVector(float x, float y, float z) { GpuUniforms.uniform3f(id, location, x, y, z); }
        public void setVector(float x, float y, float z, float w) { GpuUniforms.uniform4f(id, location, x, y, z, w); }
        public void setFloats(float[] values) { GL41.glProgramUniform1fv(id, location, values); }
        public void setColors(float[] values) { GL41.glProgramUniform4fv(id, location, values); }
        public void setMatrix(Matrix4fc matrix) {
            try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
                GL41.glProgramUniformMatrix4fv(id, location, false, matrix.get(stack.mallocFloat(16)));
            }
        }
    }

    @Override
    public void close() {
        com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.forgetProgram(id);
        GpuUniforms.clearUniformProgram(id);
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferRetirement.retiringProgram(id);
        org.lwjgl.opengl.GL20.glDeleteProgram(id);
    }
}
