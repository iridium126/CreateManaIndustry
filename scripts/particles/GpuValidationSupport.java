import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;

/** Shared hidden OpenGL 4.5 context for the off-screen validation fixtures. */
public final class GpuValidationSupport {
    private static GLFWErrorCallback callback;

    private GpuValidationSupport() {}

    /** Prefer the resolved game/production classpath; optional extracted vanilla assets are opt-in. */
    public static InputStream openResource(String path) throws IOException {
        var resource = GpuValidationSupport.class.getClassLoader().getResourceAsStream(path);
        String override = System.getProperty("cmi.validation.vanillaResourceRoot");
        if (resource != null || override == null || !path.startsWith("assets/minecraft/")) return resource;
        Path root = Path.of(override).toAbsolutePath().normalize();
        Path resolved = root.resolve(path).normalize();
        return resolved.startsWith(root) && Files.isRegularFile(resolved) ? Files.newInputStream(resolved) : null;
    }

    public static long open(int width, int height, String title, boolean coreProfile) {
        if (callback != null) throw new IllegalStateException("Validation context already open");
        callback = GLFWErrorCallback.createPrint(System.err);
        callback.set();
        long window = 0;
        try {
            if (!GLFW.glfwInit()) throw new AssertionError("GLFW initialization failed");
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 4);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 5);
            if (coreProfile) GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
            window = GLFW.glfwCreateWindow(width, height, title, 0, 0);
            if (window == 0) throw new AssertionError("OpenGL 4.5 context unavailable");
            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();
            return window;
        } catch (RuntimeException | Error failure) {
            close(window);
            throw failure;
        }
    }

    public static long open(String title) {
        return open(64, 64, title, false);
    }

    public static void close(long window) {
        if (window != 0) GLFW.glfwDestroyWindow(window);
        GLFW.glfwTerminate();
        if (callback != null) {
            GLFW.glfwSetErrorCallback(null);
            callback.free();
            callback = null;
        }
    }
}
