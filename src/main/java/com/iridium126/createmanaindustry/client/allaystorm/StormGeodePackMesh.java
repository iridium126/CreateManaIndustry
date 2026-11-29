package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuPrograms;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms;
import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.joml.Matrix4f;
import org.lwjgl.opengl.*;

/** Feeds the GPU-generated solid fragments into Minecraft's pack-aware entity material. */
final class StormGeodePackMesh implements AutoCloseable {
    private static final int STRIDE = 8 * Float.BYTES;
    private static final int MAX_VERTICES = 256 * 24 + 128 * 72;
    final int captureProgram;
    private final int captureBuffer, captureArray, drawArray;

    StormGeodePackMesh(String vertexSource) {
        int shader = GL20.glCreateShader(GL20.GL_VERTEX_SHADER);
        int program = GL20.glCreateProgram();
        try {
            GL20.glShaderSource(shader, vertexSource);
            GL20.glCompileShader(shader);
            if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == 0)
                throw new IllegalStateException(GL20.glGetShaderInfoLog(shader));
            GL20.glAttachShader(program, shader);
            GL30.glTransformFeedbackVaryings(program, new CharSequence[]{"vRelative", "vNormal", "vAtlasUv"},
                    GL30.GL_INTERLEAVED_ATTRIBS);
            GL20.glLinkProgram(program);
            if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == 0)
                throw new IllegalStateException(GL20.glGetProgramInfoLog(program));
            GL20.glDetachShader(program, shader);
        } catch (RuntimeException error) {
            GL20.glDeleteProgram(program);
            throw error;
        } finally {
            GL20.glDeleteShader(shader);
        }
        captureProgram = program;
        captureBuffer = GL45.glCreateBuffers();
        GL45.glNamedBufferData(captureBuffer, (long) STRIDE * MAX_VERTICES, GL15.GL_STREAM_DRAW);
        captureArray = GL45.glCreateVertexArrays();
        drawArray = GL45.glCreateVertexArrays();
        GL45.glVertexArrayVertexBuffer(drawArray, 0, captureBuffer, 0, STRIDE);
        attribute(0, 3, 0);
        attribute(5, 3, 3 * Float.BYTES);
        attribute(2, 2, 6 * Float.BYTES);
    }

    private void attribute(int index, int size, int offset) {
        GL45.glEnableVertexArrayAttrib(drawArray, index);
        GL45.glVertexArrayAttribFormat(drawArray, index, size, GL11.GL_FLOAT, false, offset);
        GL45.glVertexArrayAttribBinding(drawArray, index, 0);
    }

    void draw(Matrix4f view, Matrix4f projection, int light, int lod) {
        int rocks = 256 / lod, crystals = 128 / lod;
        GpuBindings.program(captureProgram);
        GL30.glBindVertexArray(captureArray);
        int previous = GL30.glGetIntegeri(GL30.GL_TRANSFORM_FEEDBACK_BUFFER_BINDING, 0);
        int generic = GL11.glGetInteger(GL30.GL_TRANSFORM_FEEDBACK_BUFFER_BINDING);
        boolean discarded = GL11.glIsEnabled(GL30.GL_RASTERIZER_DISCARD);
        GL30.glBindBufferBase(GL30.GL_TRANSFORM_FEEDBACK_BUFFER, 0, captureBuffer);
        GL11.glEnable(GL30.GL_RASTERIZER_DISCARD);
        GL30.glBeginTransformFeedback(GL11.GL_TRIANGLES);
        try {
            int mode = GpuUniforms.loc(captureProgram, "uMode");
            GL20.glUniform1i(mode, 0);
            GL31.glDrawArraysInstanced(GL11.GL_TRIANGLES, 0, 24, rocks);
            GL20.glUniform1i(mode, 1);
            GL31.glDrawArraysInstanced(GL11.GL_TRIANGLES, 0, 72, crystals);
        } finally {
            GL30.glEndTransformFeedback();
            GL30.glBindBufferBase(GL30.GL_TRANSFORM_FEEDBACK_BUFFER, 0, previous);
            GL15.glBindBuffer(GL30.GL_TRANSFORM_FEEDBACK_BUFFER, generic);
            if (!discarded) GL11.glDisable(GL30.GL_RASTERIZER_DISCARD);
        }
        GL42.glMemoryBarrier(GL42.GL_TRANSFORM_FEEDBACK_BARRIER_BIT | GL42.GL_VERTEX_ATTRIB_ARRAY_BARRIER_BIT);

        var material = RenderType.entitySolid(TextureAtlas.LOCATION_BLOCKS);
        material.setupRenderState();
        try {
            var shader = com.mojang.blaze3d.systems.RenderSystem.getShader();
            if (shader == null) throw new IllegalStateException("Entity solid shader unavailable");
            shader.setDefaultUniforms(VertexFormat.Mode.TRIANGLES, view, projection, Minecraft.getInstance().getWindow());
            GpuPrograms.applyExternal(shader);
            try {
                com.mojang.blaze3d.systems.RenderSystem.disableCull();
                GL30.glBindVertexArray(drawArray);
                GL20.glVertexAttrib4f(1, 1, 1, 1, 1);
                int overlay = OverlayTexture.NO_OVERLAY;
                GL30.glVertexAttribI2i(3, overlay & 65535, overlay >>> 16);
                GL30.glVertexAttribI2i(4, light & 65535, light >>> 16);
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, rocks * 24 + crystals * 72);
            } finally {
                GpuPrograms.clearExternal(shader);
            }
        } finally {
            material.clearRenderState();
        }
    }

    @Override public void close() {
        GL30.glDeleteVertexArrays(captureArray);
        GL30.glDeleteVertexArrays(drawArray);
        GpuBufferNames.delete(captureBuffer);
        GpuPrograms.delete(captureProgram);
    }
}

