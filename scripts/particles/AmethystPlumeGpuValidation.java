import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderSources;
import com.iridium126.createmanaindustry.client.render.amethystthruster.AmethystPlumeBatch;
import com.iridium126.createmanaindustry.client.render.amethystthruster.AmethystPlumeGpu;
import com.mojang.blaze3d.systems.RenderSystem;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.*;

/** Runs the packaged plume shaders on a real OpenGL driver without starting Minecraft. */
public final class AmethystPlumeGpuValidation implements AutoCloseable {
    private static final String SHADERS = "shaders/amethystthruster/";
    private static final Vector3d X = new Vector3d(1, 0, 0);
    private static final Vector3d Z = new Vector3d(0, 0, 1);
    private static final Vector3d ZERO = new Vector3d();
    private final AmethystPlumeBatch batch = new AmethystPlumeBatch();
    private final FloatBuffer upload = BufferUtils.createFloatBuffer(AmethystPlumeGpu.MAX_PLUMES * AmethystPlumeGpu.WORDS_PER_PLUME);
    private final int framebuffer = GL45.glCreateFramebuffers();
    private int width, height, color, depth;

    private record Camera(Vector3f eye, Matrix4f viewProjection) {}

    private static String shader(String name) {
        return GpuShaderSources.load(SHADERS + name, SHADERS, path -> {
            String resource = "assets/createmanaindustry/" + path;
            try (var stream = AmethystPlumeGpuValidation.class.getClassLoader().getResourceAsStream(resource)) {
                if (stream == null) throw new IllegalStateException("Missing GPU fixture resource " + resource);
                return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        });
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private void resize(int width, int height) {
        if (this.width == width && this.height == height) return;
        GL11.glDeleteTextures(color);
        this.width = width;
        this.height = height;
        color = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
        GL45.glTextureStorage2D(color, 1, GL11.GL_RGBA8, width, height);
        GL45.glNamedFramebufferTexture(framebuffer, GL30.GL_COLOR_ATTACHMENT0, color, 0);
        attachDepth(GL30.GL_DEPTH_COMPONENT32F);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        GL11.glViewport(0, 0, width, height);
    }

    private void attachDepth(int format) {
        GL11.glDeleteTextures(depth);
        depth = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
        if (format == GL11.GL_DEPTH_COMPONENT) {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, depth);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, format, width, height, 0,
                    GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, 0L);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        } else {
            GL45.glTextureStorage2D(depth, 1, format, width, height);
        }
        GL45.glTextureParameteri(depth, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL45.glNamedFramebufferTexture(framebuffer, GL30.GL_DEPTH_ATTACHMENT, depth, 0);
        check(GL45.glCheckNamedFramebufferStatus(framebuffer, GL30.GL_FRAMEBUFFER) == GL30.GL_FRAMEBUFFER_COMPLETE,
                "incomplete off-screen framebuffer");
    }

    private Camera camera(Vector3f eye, Vector3f aim, float fov) {
        return new Camera(eye, new Matrix4f().perspective((float) Math.toRadians(fov), (float) width / height, 0.05f, 128)
                .lookAt(new Vector3f(), aim.sub(eye, new Vector3f()), new Vector3f(0, 1, 0)));
    }

    private void clear(double depthValue) {
        GL11.glDepthMask(true);
        GL11.glClearDepth(depthValue);
        GL11.glClearColor(0.05f, 0.06f, 0.08f, 1);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
    }

    private void append(Camera camera, Vector3f muzzle, Vector3f direction, Vector3f side, int number, float seed) {
        Vector3f relative = muzzle.sub(camera.eye, new Vector3f());
        batch.add(relative.x, relative.y, relative.z, new Vector3d(direction), new Vector3d(side), ZERO,
                relative.lengthSquared(), number, seed);
    }

    private void draw(AmethystPlumeGpu gpu, Camera camera, float seconds, int sparkLimit) {
        int count = batch.size();
        if (count > 0) {
            check(gpu.copySceneDepth(framebuffer, depth, width, height), "unable to snapshot depth");
            gpu.upload(batch.write(upload.clear(), 32, sparkLimit), count);
        }
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(false);
        GL11.glEnable(GL11.GL_BLEND);
        gpu.draw(camera.viewProjection, seconds, count);
        check(GL11.glGetError() == GL11.GL_NO_ERROR, "plume draw GL error");
    }

    private ByteBuffer read() {
        ByteBuffer bytes = BufferUtils.createByteBuffer(width * height * 4);
        GL11.glReadPixels(0, 0, width, height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, bytes);
        return bytes;
    }

    private static int changed(ByteBuffer before, ByteBuffer after) {
        int changed = 0;
        for (int i = 0; i < before.capacity(); i += 4) {
            if (before.getInt(i) != after.getInt(i)) changed++;
            check(before.get(i + 3) == after.get(i + 3), "plume modified scene alpha");
        }
        return changed;
    }

    private void verify(AmethystPlumeGpu gpu) {
        resize(512, 320);
        Camera camera = camera(new Vector3f(3.5f, 1.8f, 8), new Vector3f(), 52);
        var rotation = new Matrix3f().rotationYXZ(0.49f, 0.38f, -0.32f);
        clear(1.0);
        ByteBuffer blank = read();
        for (int type : new int[]{-1,-2}) {
            for (float age : new float[]{.21f,.46f,.68f}) {
                clear(1.);
                var origin = new Vector3f(camera.eye).negate();
                upload.clear().put(origin.x).put(origin.y).put(origin.z).put(type)
                        .put(0).put(1).put(0).put(type == -1 ? 24 : 1)
                        .put(1).put(0).put(0).put(.52f)
                        .put(age).put(age * (type == -1 ? 14 : 64)).put(0).put(0).flip();
                gpu.upload(upload,1);
                GL11.glDisable(GL11.GL_DEPTH_TEST);
                GL11.glDepthMask(false);
                GL11.glEnable(GL11.GL_BLEND);
                gpu.draw(camera.viewProjection,0,0,depth,1);
                check(changed(blank,read()) > 0,"missing local light " + type + " at " + age);
            }
        }
        for (boolean rotated : new boolean[]{false, true}) {
            for (int i = 0; i < 6; i++) {
                Vector3f direction = new Vector3f().setComponent(i / 2, (i & 1) == 0 ? 1 : -1);
                Vector3f side = direction.y == 0 ? direction.cross(new Vector3f(0, 1, 0), new Vector3f()) : new Vector3f(1, 0, 0);
                if (rotated) {
                    rotation.transform(direction);
                    rotation.transform(side);
                }
                Vector3f nozzle = direction.mul(0.502f, new Vector3f());
                clear(1.0);
                batch.clear();
                append(camera, nozzle, direction, side, 0, 1.8f);
                draw(gpu, camera, 1.17f, 24);
                ByteBuffer visible = read();
                check(changed(blank, visible) > 800, "missing exhaust for direction " + direction);
                Vector3f nearNozzle = nozzle.fma(0.26f, direction, new Vector3f()).sub(camera.eye);
                Vector4f clip = camera.viewProjection.transform(new Vector4f(nearNozzle, 1));
                int x = Math.round((clip.x / clip.w * 0.5f + 0.5f) * width);
                int y = Math.round((clip.y / clip.w * 0.5f + 0.5f) * height);
                int blue = (y * width + x) * 4 + 2;
                check(Byte.toUnsignedInt(visible.get(blue)) - Byte.toUnsignedInt(blank.get(blue)) > 14,
                        "jet misaligned with projected muzzle for " + direction);
            }
        }
        batch.clear();
        append(camera, new Vector3f(0.502f, 0, 0), new Vector3f(1, 0, 0), new Vector3f(0, 0, 1), 0, 1.8f);
        clear(0.10);
        draw(gpu, camera, 1.17f, 24);
        check(changed(blank, read()) == 0, "opaque depth did not occlude both passes");
        clear(1.0);
        draw(gpu, camera, 1.17f, 0);
        ByteBuffer onlyVolume = read();
        clear(1.0);
        draw(gpu, camera, 1.17f, 24);
        check(changed(onlyVolume, read()) > 20, "no GPU spark contribution");
        clear(1.0);
        batch.clear();
        draw(gpu, camera, 1.17f, 24);
        check(changed(blank, read()) == 0, "stale plume with no active emitters");
        check(!gpu.copySceneDepth(framebuffer, depth, width + 1, height), "accepted a depth texture with incorrect dimensions");

        for (int n = 31; n >= 0; n--) {
            int distance = 3 * n;
            batch.add(distance, 0, 0, X, Z, ZERO, distance * distance, n, 1.8f);
        }
        check(batch.size() == 24, "incorrect visible source cap");
        var records = batch.write(upload.clear(), 16, 4);
        for (int n = 0; n < 24; n++) {
            int offset = n * AmethystPlumeGpu.WORDS_PER_PLUME;
            int distance = 3 * (23 - n);
            check(records.get(offset) == distance, "nearest nozzles were not drawn back to front");
            int steps = distance <= 64 ? 16 : 12;
            int sparks = distance <= 32 ? 4 : distance <= 64 ? 2 : 1;
            check(records.get(offset + 3) == steps && records.get(offset + 7) == sparks, "quality cap or LOD");
        }
        check(!batch.admits(87 * 87, 29), "accepted farther emitter into full batch");
        System.out.println("PASS six orientations and rotated mounts, scene depth, GPU sparks, shutoff, nearest-nozzle cap and LOD");
    }

    private void verifyDepthFormatsAndBindings(AmethystPlumeGpu gpu) {
        Camera close = camera(new Vector3f(1.34f, 0.03f, 0.14f), new Vector3f(3.6f, 0.01f, 0.03f), 54);
        batch.clear();
        append(close, new Vector3f(0.502f, 0, 0), new Vector3f(1, 0, 0), new Vector3f(0, 0, 1), 0, 1.8f);
        int indexed = GL45.glCreateBuffers();
        int generic = GL45.glCreateBuffers();
        int alignment = GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_OFFSET_ALIGNMENT);
        try {
            GL45.glNamedBufferData(indexed, alignment + 64L, GL15.GL_STATIC_DRAW);
            GL30.glBindBufferRange(GL43.GL_SHADER_STORAGE_BUFFER, 0, indexed, alignment, 64);
            GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, generic);
            for (int format : new int[]{GL11.GL_DEPTH_COMPONENT, GL30.GL_DEPTH32F_STENCIL8}) {
                attachDepth(format);
                clear(1.0);
                ByteBuffer blank = read();
                draw(gpu, close, 2.24f, 24);
                check(changed(blank, read()) > 800, "near-plane intersection lost visible volume");
                clear(0.0);
                draw(gpu, close, 2.24f, 24);
                check(changed(blank, read()) == 0, "depth occlusion failed for format 0x" + Integer.toHexString(format));
                check(GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING) == generic
                        && GL30.glGetIntegeri(GL43.GL_SHADER_STORAGE_BUFFER_BINDING, 0) == indexed
                        && GL32.glGetInteger64i(GL43.GL_SHADER_STORAGE_BUFFER_START, 0) == alignment
                        && GL32.glGetInteger64i(GL43.GL_SHADER_STORAGE_BUFFER_SIZE, 0) == 64,
                        "foreign SSBO bindings were not restored");
            }
        } finally {
            GL15.glDeleteBuffers(generic);
            GL15.glDeleteBuffers(indexed);
        }
        System.out.println("PASS near-plane intersection, vanilla and depth-stencil snapshots, foreign GPU binding restore");
    }

    private void measure(AmethystPlumeGpu gpu, int count) {
        resize(1280, 720);
        Camera camera = count == 1
                ? camera(new Vector3f(2.54f, 1.55f, 6.2f), new Vector3f(1.90f, 0.02f, 0), 43)
                : camera(new Vector3f(10, 0, 22), new Vector3f(10, 0, 0), 53);
        int timer = GL33.glGenQueries();
        long[] samples = new long[16];
        try {
            for (int i = -4; i < samples.length; i++) {
                clear(1.0);
                batch.clear();
                for (int n = 0; n < count; n++) {
                    Vector3f origin = count == 1 ? new Vector3f(0.502f, 0, 0)
                            : new Vector3f(0.5f + n % 5 * 4.8f, 5.8f - n / 5 * 2.85f, 0);
                    append(camera, origin, new Vector3f(1, 0, 0), new Vector3f(0, 0, 1), n, 1.6f + n * 0.14f);
                }
                GL33.glBeginQuery(GL33.GL_TIME_ELAPSED, timer);
                draw(gpu, camera, 1.17f + i * 0.047f, 24);
                GL33.glEndQuery(GL33.GL_TIME_ELAPSED);
                long nanos = GL33.glGetQueryObjectui64(timer, GL33.GL_QUERY_RESULT);
                if (i >= 0) samples[i] = nanos;
            }
            Arrays.sort(samples);
            System.out.printf("GPU 1280x720, %d nozzle(s), depth copy + two draws: median %.3f ms, max %.3f ms%n",
                    count, samples[samples.length / 2] / 1e6, samples[samples.length - 1] / 1e6);
        } finally {
            GL33.glDeleteQueries(timer);
        }
    }

    @Override
    public void close() {
        GL20.glUseProgram(0);
        GL11.glDeleteTextures(color);
        GL11.glDeleteTextures(depth);
        GL30.glDeleteFramebuffers(framebuffer);
    }

    public static void main(String[] args) {
        long window = GpuValidationSupport.open("Amethyst plume off-screen validation");
        RenderSystem.initRenderThread();
        try (var fixture = new AmethystPlumeGpuValidation()) {
            System.out.println("GPU: " + GL11.glGetString(GL11.GL_RENDERER));
            try (var gpu = new AmethystPlumeGpu(AmethystPlumeGpuValidation::shader)) {
                fixture.verify(gpu);
                fixture.verifyDepthFormatsAndBindings(gpu);
                fixture.measure(gpu, 1);
                fixture.measure(gpu, 24);
            }
            try (var gpu = new AmethystPlumeGpu(AmethystPlumeGpuValidation::shader)) {
                fixture.verify(gpu);
                System.out.println("PASS shader and depth resources recreated after close");
            }
        } finally {
            GpuValidationSupport.close(window);
        }
    }
}
