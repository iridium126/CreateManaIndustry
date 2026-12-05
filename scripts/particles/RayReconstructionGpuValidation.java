package com.iridium126.createmanaindustry.client.dlss;

import com.iridium126.createmanaindustry.client.particles.engine.spatial.StormGpuDevices;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import javax.imageio.ImageIO;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL45.*;

/** Real NGX round trip used before admitting an IterationRP reconstruction path. */
public final class RayReconstructionGpuValidation {
    private RayReconstructionGpuValidation() {}

    public static void main(String[] args) throws Exception {
        require(args.length <= 1, "Use -PrrRuntime to override the bundled NGX runtime directory");
        require(glfwInit(), "GLFW initialization failed");
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 5);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        long window = glfwCreateWindow(32, 32, "CMI Ray Reconstruction validation", 0, 0);
        try {
            require(window != 0, "OpenGL 4.5 unavailable");
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            System.out.println(glGetString(GL_RENDERER));
            require(DlssInterop.supported(), "GL shared textures or fences unavailable");
            var adapter = StormGpuDevices.renderAdapter();
            require(adapter.luid() != 0 && adapter.nodes() == 1, "Invalid OpenGL adapter LUID");
            Path test = Path.of("build/iterationrp-rtx/hardware-probe");
            Path runtime = args.length == 0 ? DlssNative.loadRayReconstruction(test) : Path.of(args[0]);
            DlssNative.load(test);
            require(Files.isRegularFile(runtime.resolve("nvngx_dlssd.dll")), "Missing Ray Reconstruction runtime");
            Path cache = Files.createDirectories(test.resolve("ngx")).toAbsolutePath();
            verify(adapter.luid(), runtime, cache, 640, 360, 640, 360);
            verify(adapter.luid(), runtime, cache, 640, 360, 960, 540);
        } finally {
            if (window != 0) glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private static void verify(long luid, Path runtime, Path cache, int width, int height, int outWidth, int outHeight)
            throws Exception {
        long session = DlssNative.createRayReconstruction(luid, width, height, outWidth, outHeight,
                runtime.toString(), cache.toString());
        var slots = new DlssInterop[DlssNative.SLOTS];
        try {
            for (int i = 0; i < slots.length; i++)
                slots[i] = new DlssInterop(session, i, width, height, outWidth, outHeight, true);
            var matrices = new float[32];
            new Matrix4f().get(matrices, 0);
            new Matrix4f().perspective(1f, (float) width / height, 0.05f, 128, true).transpose().get(matrices, 16);
            var times = new double[32];
            var random = new Random(41729);
            var noisy = new float[width * height * 4];
            double rawError = 0;
            double reconstructedError = 0;
            for (int frame = 0; frame < 8 + times.length; frame++) {
                int slot = frame % slots.length;
                long token = frame + 2L;
                fill(slots[slot].textures, width, height, frame, random, noisy);
                boolean reset = frame == 0 || frame == 8 + times.length / 2;
                if (reset) {
                    try {
                        DlssNative.evaluateRayReconstruction(session, slot, token, 0, 0, 16.67f,
                                true, true, new float[31], false);
                        throw new AssertionError("Malformed matrix was accepted");
                    } catch (IllegalStateException expected) {
                        require(expected.getMessage().contains("4x4"), "Wrong failure for malformed matrix");
                    }
                }
                slots[slot].publish(token);
                DlssNative.evaluateRayReconstruction(session, slot, token, 0, 0, 16.67f,
                        reset, true, matrices, (frame & 1) == 0);
                slots[slot].acquire(token);
                float[] left = read(slots[slot].textures[DlssInterop.OUTPUT], outWidth / 4, outHeight / 2);
                float[] right = read(slots[slot].textures[DlssInterop.OUTPUT], outWidth * 3 / 4, outHeight / 2);
                require(left[0] > 0.5f && left[0] > left[2] && right[2] > 0.5f && right[2] > right[0],
                        "NGX did not preserve the HDR regions: " + Arrays.toString(left) + " " + Arrays.toString(right));
                double ms = DlssNative.pollGpuTime(session, slot);
                require(ms > 0, "Missing NGX GPU timestamp");
                if (frame >= 8) {
                    times[frame - 8] = ms;
                    rawError += Math.pow(noisy[(width / 4 + height / 2 * width) * 4] - 1.5, 2);
                    reconstructedError += Math.pow(left[0] - 1.5, 2);
                }
                if (frame == times.length + 7 && width == outWidth) {
                    Path images = cache.getParent();
                    writePng(images.resolve("synthetic-input.png"), width, height, noisy);
                    var reconstruction = new float[outWidth * outHeight * 4];
                    glGetTextureImage(slots[slot].textures[DlssInterop.OUTPUT], 0, GL_RGBA, GL_FLOAT, reconstruction);
                    writePng(images.resolve("synthetic-reconstruction.png"), outWidth, outHeight, reconstruction);
                }
            }
            require(glGetError() == GL_NO_ERROR, "Unexpected OpenGL error");
            Arrays.sort(times);
            System.out.printf("PASS RR %dx%d -> %dx%d, NGX GPU P50 %.3f ms P95 %.3f ms (%d samples)%n",
                    width, height, outWidth, outHeight, times[15], times[30], times.length);
            System.out.printf("HDR stationary red sample RMSE vs reference: noisy %.4f, reconstructed %.4f%n",
                    Math.sqrt(rawError / times.length), Math.sqrt(reconstructedError / times.length));
        } finally {
            DlssNative.destroy(session);
            for (var slot : slots) if (slot != null) slot.close();
        }
    }

    private static void fill(int[] textures, int width, int height, int frame, Random random, float[] noisy) {
        int boundary = width / 2 + ((frame & 7) - 4) * 2;
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            int pixel = (y * width + x) * 4;
            float noise = 0.65f + 0.70f * random.nextFloat();
            boolean left = x < boundary;
            noisy[pixel] = (left ? 1.5f : 0.08f) * noise;
            noisy[pixel + 1] = (left ? 0.25f : 0.15f) * noise;
            noisy[pixel + 2] = (left ? 0.1f : 1.25f) * noise;
            noisy[pixel + 3] = 1;
        }
        glTextureSubImage2D(textures[DlssInterop.COLOR], 0, 0, 0, width, height, GL_RGBA, GL_FLOAT, noisy);
        glClearTexImage(textures[DlssInterop.DEPTH], 0, GL_RED, GL_FLOAT, new float[]{0.8f});
        glClearTexSubImage(textures[DlssInterop.DEPTH], 0, 0, 0, 0, boundary, height, 1,
                GL_RED, GL_FLOAT, new float[]{0.5f});
        glClearTexImage(textures[DlssInterop.MOTION], 0, GL_RG, GL_FLOAT, new float[]{0, 0});
        glClearTexSubImage(textures[DlssInterop.MOTION], 0, 0, 0, 0, boundary, height, 1,
                GL_RG, GL_FLOAT, new float[]{(frame & 7) == 0 ? 14f : -2f, 0});
        glClearTexImage(textures[DlssInterop.DIFFUSE_ALBEDO], 0, GL_RGBA, GL_FLOAT, new float[]{0.5f, 0.5f, 0.5f, 0});
        glClearTexImage(textures[DlssInterop.SPECULAR_ALBEDO], 0, GL_RGBA, GL_FLOAT, new float[]{0.04f, 0.04f, 0.04f, 0});
        glClearTexImage(textures[DlssInterop.NORMAL_ROUGHNESS], 0, GL_RGBA, GL_FLOAT, new float[]{0, 0, 1, 0.35f});
        glClearTexImage(textures[DlssInterop.SPECULAR_HIT_DISTANCE], 0, GL_RED, GL_FLOAT, new float[]{3f});
        glClearTexImage(textures[DlssInterop.DEPTH_OF_FIELD], 0, GL_RED, GL_FLOAT, new float[]{0});
        glClearTexImage(textures[DlssInterop.EXPOSURE], 0, GL_RED, GL_FLOAT, new float[]{1});
    }

    private static float[] read(int texture, int x, int y) {
        var pixel = new float[4];
        glGetTextureSubImage(texture, 0, x, y, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, pixel);
        return pixel;
    }

    private static void writePng(Path path, int width, int height, float[] rgb) throws Exception {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            int i = (y * width + x) * 4;
            image.setRGB(x, height - 1 - y, display(rgb[i]) << 16 | display(rgb[i + 1]) << 8 | display(rgb[i + 2]));
        }
        ImageIO.write(image, "png", path.toFile());
    }

    private static int display(float linear) {
        double positive = Math.max(0, linear);
        return (int) Math.round(Math.pow(positive / (1 + positive), 1 / 2.2) * 255);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
