package com.iridium126.createmanaindustry.client.render.mist;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderResources;
import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import com.iridium126.createmanaindustry.client.render.shaderpack.WorldEffectProgram;
import com.mojang.blaze3d.systems.RenderSystem;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuPrograms;

import java.util.List;

import static org.lwjgl.opengl.GL45.*;

/** Only relative motion needs a cube. Static reachability lives in MistFields. */
final class MistDepthAtlas {
    private static final float[] FAR = {1};
    private static final float[] MATRIX = new float[16];
    private static int normal, fine, empty, framebuffer, vao, program;
    static final int FINE_SLOTS = 4;

    private static int pool(int size, int slots, int levels) {
        int texture = glCreateTextures(GL_TEXTURE_CUBE_MAP_ARRAY);
        glTextureStorage3D(texture, levels, GL_DEPTH_COMPONENT32F, size,size,6 * slots);
        glTextureParameteri(texture,GL_TEXTURE_MIN_FILTER,GL_NEAREST_MIPMAP_NEAREST);
        glTextureParameteri(texture,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        glTextureParameteri(texture,GL_TEXTURE_MAX_LEVEL,levels-1);
        return texture;
    }

    static void begin() {
        if (program == 0) {
            var resources = GpuShaderResources.loader(CreateManaIndustry.MODID,"shaders/worldeffects/");
            program = GpuShaderCompiler.graphics("mist_occlusion",resources.apply("mist_occlusion.vsh"),
                    resources.apply("mist_occlusion.fsh"));
            vao = glCreateVertexArrays();
            glEnableVertexArrayAttrib(vao,0);
            glVertexArrayAttribFormat(vao,0,4,GL_FLOAT,false,0);
            glVertexArrayAttribBinding(vao,0,0);
            framebuffer = glCreateFramebuffers();
            glNamedFramebufferDrawBuffer(framebuffer,GL_NONE);
            glNamedFramebufferReadBuffer(framebuffer,GL_NONE);
        }
        GpuBindings.program(program);
        glBindVertexArray(vao);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER,framebuffer);
        glDisable(GL_SCISSOR_TEST);
        RenderSystem.disableCull();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.depthFunc(GL_LESS);
    }

    static void render(int slot, int size, List<MistOcclusion.Draw> draws) {
        if (size == 256 && fine == 0) fine = pool(256,FINE_SLOTS,1);
        if (size != 256 && normal == 0) normal = pool(128,32,2);
        int texture = size == 256 ? fine : normal;
        int level = size == 64 ? 1 : 0;
        int first = slot * 6;
        glClearTexSubImage(texture,level,0,0,first,size,size,6,GL_DEPTH_COMPONENT,GL_FLOAT,FAR);
        RenderSystem.viewport(0,0,size,size);
        for (int face = 0; face < 6; face++) {
            boolean attached = false;
            for (var draw : draws) {
                if ((draw.faces() & (1 << face)) == 0) continue;
                if (!attached) {
                    glNamedFramebufferTextureLayer(framebuffer,GL_DEPTH_ATTACHMENT,texture,level,first+face);
                    glUniform1i(5,face);
                    attached = true;
                }
                glUniformMatrix4fv(0,false,draw.transform().get(MATRIX));
                glUniform1i(4,draw.exclude());
                glVertexArrayVertexBuffer(vao,0,draw.mesh().buffer,0,16);
                glDrawArrays(GL_TRIANGLES,0,draw.mesh().count);
            }
        }
    }

    static void bind(WorldEffectProgram shader) {
        // Keep both cube samplers complete when only one pool has been allocated.
        int fallback = normal != 0 ? normal : fine;
        if (fallback == 0) {
            if (empty == 0) empty = pool(1,1,1);
            fallback = empty;
        }
        glBindTextureUnit(10, normal != 0 ? normal : fallback);
        glBindTextureUnit(11, fine != 0 ? fine : fallback);
        glBindSampler(10,0);
        glBindSampler(11,0);
        shader.getUniform("CmiMistBlockers").setInt(10);
        shader.getUniform("CmiMistFineDepth").setInt(11);
    }

    static void close() {
        if (normal != 0) glDeleteTextures(normal);
        if (fine != 0) glDeleteTextures(fine);
        if (empty != 0) glDeleteTextures(empty);
        if (framebuffer != 0) glDeleteFramebuffers(framebuffer);
        if (vao != 0) glDeleteVertexArrays(vao);
        GpuPrograms.delete(program);
        normal = fine = empty = framebuffer = vao = program = 0;
    }
}
