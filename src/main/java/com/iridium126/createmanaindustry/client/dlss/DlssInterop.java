package com.iridium126.createmanaindustry.client.dlss;

import com.iridium126.createmanaindustry.client.gpu.state.GpuGlErrors;
import java.util.Arrays;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import static org.lwjgl.opengl.EXTMemoryObject.*;
import static org.lwjgl.opengl.EXTMemoryObjectWin32.*;
import static org.lwjgl.opengl.EXTSemaphore.*;
import static org.lwjgl.opengl.EXTSemaphoreWin32.*;
import static org.lwjgl.opengl.GL45.*;
import static org.lwjgl.system.MemoryUtil.memAddress;

final class DlssInterop implements AutoCloseable {
    static final int COLOR = 0, DEPTH = 1, MOTION = 2, OUTPUT = 3;
    static final int DIFFUSE_ALBEDO = 4, SPECULAR_ALBEDO = 5, NORMAL_ROUGHNESS = 6,
            SPECULAR_HIT_DISTANCE = 7, DEPTH_OF_FIELD = 8, EXPOSURE = 9;
    private static final int[] FORMATS = {GL_RGBA16F, GL_R32F, GL_RG16F, GL_RGBA16F,
            GL_RGBA16F, GL_RGBA16F, GL_RGBA16F, GL_R32F, GL_R16F, GL_R32F};
    final int[] textures;
    private final int[] layouts;
    private int published, evaluated;

    static boolean supported() {
        var gl = GL.getCapabilities();
        return gl.OpenGL45 && gl.GL_EXT_memory_object_win32 && gl.GL_EXT_semaphore_win32
                && gl.glTextureStorageMem2DEXT != 0;
    }

    DlssInterop(long session, int slot, int width, int height, int outputWidth, int outputHeight) {
        this(session, slot, width, height, outputWidth, outputHeight, false);
    }

    DlssInterop(long session, int slot, int width, int height, int outputWidth, int outputHeight,
                boolean rayReconstruction) {
        this(session, slot, width, height, outputWidth, outputHeight, rayReconstruction, false);
    }

    DlssInterop(long session, int slot, int width, int height, int outputWidth, int outputHeight,
                boolean extraPlanes, boolean packedNormals) {
        int count = extraPlanes ? FORMATS.length : DIFFUSE_ALBEDO;
        textures = new int[count];
        layouts = new int[count];
        Arrays.fill(layouts, GL_LAYOUT_GENERAL_EXT);
        long[] handles = new long[2 * count + 2];
        DlssNative.exportTextures(session, slot, handles);
        try {
            GpuGlErrors.begin("Importing DLSS textures and fences");
            for (int i = 0; i < textures.length; ++i) {
                int memory = glCreateMemoryObjectsEXT();
                try {
                    glMemoryObjectParameteriEXT(memory, GL_DEDICATED_MEMORY_OBJECT_EXT, GL_TRUE);
                    glImportMemoryWin32HandleEXT(memory, handles[i + count + 2],
                            GL_HANDLE_TYPE_D3D12_RESOURCE_EXT, handles[i]);
                    int texture = glCreateTextures(GL_TEXTURE_2D);
                    textures[i] = texture;
                    int format = packedNormals && i == NORMAL_ROUGHNESS ? GL_RGB10_A2 : FORMATS[i];
                    glTextureStorageMem2DEXT(texture, 1, format,
                            i == EXPOSURE ? 1 : i == OUTPUT ? outputWidth : width,
                            i == EXPOSURE ? 1 : i == OUTPUT ? outputHeight : height, memory, 0);
                    glTextureParameteri(texture, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
                    glTextureParameteri(texture, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
                    glTextureParameteri(texture, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
                    glTextureParameteri(texture, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
                } finally {
                    glDeleteMemoryObjectsEXT(memory);
                }
            }
            published = glGenSemaphoresEXT();
            evaluated = glGenSemaphoresEXT();
            glImportSemaphoreWin32HandleEXT(published, GL_HANDLE_TYPE_D3D12_FENCE_EXT, handles[count]);
            glImportSemaphoreWin32HandleEXT(evaluated, GL_HANDLE_TYPE_D3D12_FENCE_EXT, handles[count + 1]);
            GpuGlErrors.check("Importing DLSS textures and fences");
        } catch (RuntimeException | LinkageError failure) {
            close();
            throw failure;
        } finally {
            for (int i = 0; i < count + 2; ++i) DlssNative.closeHandle(handles[i]);
        }
    }

    void publish(long token) {
        // Isolate fence failures from sticky errors left by a preceding foreign draw.
        GpuGlErrors.begin("Publishing DLSS inputs");
        try (var stack = MemoryStack.stackPush()) {
            glSemaphoreParameterui64EXT(published, GL_D3D12_FENCE_VALUE_EXT, token);
            nglSignalSemaphoreEXT(published, 0, 0, textures.length, memAddress(stack.ints(textures)),
                    memAddress(stack.ints(layouts)));
        }
        glFlush();
        GpuGlErrors.check("Publishing DLSS inputs");
    }

    void acquire(long token) {
        GpuGlErrors.begin("Acquiring the DLSS output");
        try (var stack = MemoryStack.stackPush()) {
            glSemaphoreParameterui64EXT(evaluated, GL_D3D12_FENCE_VALUE_EXT, token);
            nglWaitSemaphoreEXT(evaluated, 0, 0, textures.length, memAddress(stack.ints(textures)),
                    memAddress(stack.ints(layouts)));
        }
        GpuGlErrors.check("Acquiring the DLSS output");
    }

    @Override
    public void close() {
        glDeleteTextures(textures);
        if (published != 0) glDeleteSemaphoresEXT(published);
        if (evaluated != 0) glDeleteSemaphoresEXT(evaluated);
    }
}
