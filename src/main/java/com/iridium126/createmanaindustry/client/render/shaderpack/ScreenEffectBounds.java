package com.iridium126.createmanaindustry.client.render.shaderpack;

import org.joml.Matrix4fc;
import org.joml.Vector4f;

/** Conservative projection of world-space effect boxes into the active raster. */
public final class ScreenEffectBounds {
    public record Rect(int x0, int y0, int x1, int y1) {
        public int width() { return x1 - x0; }
        public int height() { return y1 - y0; }
        public Rect union(Rect other) {
            if (other == null) return this;
            return new Rect(Math.min(x0, other.x0), Math.min(y0, other.y0),
                    Math.max(x1, other.x1), Math.max(y1, other.y1));
        }
        public Rect pad(int pixels, int width, int height) {
            return new Rect(Math.max(0, x0 - pixels), Math.max(0, y0 - pixels),
                    Math.min(width, x1 + pixels), Math.min(height, y1 + pixels));
        }
    }

    private ScreenEffectBounds() {}

    /** Returns null only for a box proven outside the active view or beyond its budgeted range. */
    public static Rect project(Matrix4fc clip, Vector4f corner, int width, int height,
            double x0, double y0, double z0, double x1, double y1, double z1) {
        float left = 1, bottom = 1, right = -1, top = -1;
        int outside = 63;
        boolean intersectsCamera = false;
        for (int i = 0; i < 8; i++) {
            corner.set((float)((i & 1) == 0 ? x0 : x1), (float)((i & 2) == 0 ? y0 : y1),
                    (float)((i & 4) == 0 ? z0 : z1), 1).mul(clip);
            float w = corner.w;
            int plane = (corner.x < -w ? 1 : 0) | (corner.x > w ? 2 : 0) |
                    (corner.y < -w ? 4 : 0) | (corner.y > w ? 8 : 0) |
                    (corner.z < -w ? 16 : 0) | (corner.z > w ? 32 : 0);
            outside &= plane;
            if (w <= .01f) {
                intersectsCamera = true;
                continue;
            }
            float x = corner.x / w, y = corner.y / w;
            left = Math.min(left, x);
            right = Math.max(right, x);
            bottom = Math.min(bottom, y);
            top = Math.max(top, y);
        }
        if (outside != 0) return null;
        if (intersectsCamera) return new Rect(0, 0, width, height);
        var rect = new Rect(Math.clamp((int)Math.floor((left + 1) * width * .5f), 0, width),
                Math.clamp((int)Math.floor((bottom + 1) * height * .5f), 0, height),
                Math.clamp((int)Math.ceil((right + 1) * width * .5f), 0, width),
                Math.clamp((int)Math.ceil((top + 1) * height * .5f), 0, height));
        return rect.width() <= 0 || rect.height() <= 0 ? null : rect;
    }
}
