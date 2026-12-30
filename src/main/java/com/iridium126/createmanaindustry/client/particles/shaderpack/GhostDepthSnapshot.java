package com.iridium126.createmanaindustry.client.particles.shaderpack;

import static org.lwjgl.opengl.GL45C.*;

/** One same-frame, read-only copy of the depth attachment before the first Ghost draw. */
public final class GhostDepthSnapshot implements AutoCloseable {
    private int texture, width, height, format;

    public int capture() {
        int fbo = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        int func = glGetInteger(GL_DEPTH_FUNC);
        if (fbo == 0 || !glIsEnabled(GL_DEPTH_TEST) || (func != GL_LESS && func != GL_LEQUAL)
                || glIsEnabled(GL_POLYGON_OFFSET_FILL) || glIsEnabled(GL_STENCIL_TEST)
                || glGetInteger(GL_CLIP_ORIGIN) != GL_LOWER_LEFT || glGetInteger(GL_SAMPLES) != 0)
            return 0;
        if (glGetNamedFramebufferAttachmentParameteri(fbo, GL_DEPTH_ATTACHMENT,
                GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) != GL_TEXTURE) return 0;
        int depth = glGetNamedFramebufferAttachmentParameteri(fbo, GL_DEPTH_ATTACHMENT,
                GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
        if (depth == 0 || glGetTextureParameteri(depth, GL_TEXTURE_TARGET) != GL_TEXTURE_2D
                || glGetNamedFramebufferAttachmentParameteri(fbo, GL_DEPTH_ATTACHMENT,
                    GL_FRAMEBUFFER_ATTACHMENT_TEXTURE_LEVEL) != 0
                || glGetTextureParameteri(depth, GL_TEXTURE_BASE_LEVEL) != 0) return 0;
        int min = glGetTextureParameteri(depth, GL_TEXTURE_MIN_FILTER);
        if (min != GL_LINEAR && min != GL_NEAREST && glGetTextureParameteri(depth,GL_TEXTURE_MAX_LEVEL)!=0)
            return 0;
        int fmt = glGetTextureLevelParameteri(depth, 0, GL_TEXTURE_INTERNAL_FORMAT);
        if (fmt != GL_DEPTH_COMPONENT32F && fmt != GL_DEPTH_COMPONENT24 &&
                fmt != GL_DEPTH24_STENCIL8 && fmt != GL_DEPTH32F_STENCIL8) return 0;
        int w = glGetTextureLevelParameteri(depth, 0, GL_TEXTURE_WIDTH);
        int h = glGetTextureLevelParameteri(depth, 0, GL_TEXTURE_HEIGHT);
        if (w <= 0 || h <= 0) return 0;
        if (texture == 0 || w != width || h != height || fmt != format) {
            close();
            texture = glCreateTextures(GL_TEXTURE_2D);
            glTextureStorage2D(texture, 1, fmt, w, h);
            glTextureParameteri(texture, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTextureParameteri(texture, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            width = w; height = h; format = fmt;
        }
        glCopyImageSubData(depth, GL_TEXTURE_2D, 0, 0, 0, 0, texture, GL_TEXTURE_2D, 0, 0, 0, 0, w, h, 1);
        return texture;
    }

    @Override public void close() {
        if (texture != 0) glDeleteTextures(texture);
        texture = 0;
    }
}
