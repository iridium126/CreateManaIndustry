import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.lwjgl.glfw.*;
import org.lwjgl.opengl.*;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import com.iridium126.createmanaindustry.client.particles.emitter.ParticleTypes;
import com.iridium126.createmanaindustry.client.particles.engine.ParticlePrograms;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleShaderSource;

/** Real-driver compilation through the production candidate/commit/retirement path. */
public final class ParticleProgramLifecycleGpuValidation {
    private static int checks;
    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
    private static String source(String path) {
        return "#version 450 core\n" + ParticlePrograms.commonPrelude() + body(path);
    }
    private static String body(String path) {
        String body = ParticleShaderSource.loadResource(path, resource -> {
            try (var input = ParticleProgramLifecycleGpuValidation.class.getResourceAsStream(
                    "/assets/createmanaindustry/" + resource)) {
                String text = new String(Objects.requireNonNull(input, resource).readAllBytes(), StandardCharsets.UTF_8);
                for (String phase : List.of("spawn", "update"))
                    text = text.replace("#pragma cmi_types " + phase, ParticleTypes.shaderHooks(phase));
                return text;
            } catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
        });
        return Objects.requireNonNull(body, path);
    }
    private static final class Compiler {
        final String fail;
        final Set<Integer> created = new HashSet<>();
        Compiler(String fail) { this.fail = fail; }
        int compute(String name) {
            if (fail != null && name.endsWith(fail)) return 0;
            String text=source(name);int id;
            try{id=GpuShaderCompiler.compute(name,text);}catch(RuntimeException failure){
                try{var directory=java.nio.file.Path.of("build/model-animation-shaders");java.nio.file.Files.createDirectories(directory);java.nio.file.Files.writeString(directory.resolve(java.nio.file.Path.of(name).getFileName()),text);}catch(java.io.IOException suppressed){failure.addSuppressed(suppressed);}throw failure;
            }
            created.add(id);
            return id;
        }
        int graphics(String vertex, String fragment) {
            if (fail != null && vertex.endsWith(fail)) return 0;
            String vs = source(vertex), fs = source(fragment);
            if (Boolean.getBoolean("cmi.xess.history")) {
                var decorated = com.iridium126.createmanaindustry.client.xessfg.XessFgGpuShaderSources.particle(
                        java.nio.file.Path.of(vertex).getFileName().toString(), vs, fs);
                if (decorated != null) { vs = decorated.vertex(); fs = decorated.fragment(); }
            }
            int id = GpuShaderCompiler.graphics(vertex, vs, fs);
            created.add(id);
            return id;
        }
    }
    private static boolean rebuild(ParticlePrograms programs, Compiler compiler) throws Exception {
        var method = ParticlePrograms.class.getDeclaredMethod("rebuildWithCompiler",
                java.util.function.ToIntFunction.class, java.util.function.BiFunction.class);
        method.setAccessible(true);
        return (boolean) method.invoke(programs,
                (java.util.function.ToIntFunction<String>) compiler::compute,
                (java.util.function.BiFunction<String, String, Integer>) compiler::graphics);
    }
    private static Set<Integer> owned(ParticlePrograms programs) throws Exception {
        var ids = new HashSet<Integer>();
        // All non-static int fields are owned GL programs. Audit the entire set,
        // so adding a required kernel cannot silently omit its transfer again.
        for (var field : ParticlePrograms.class.getDeclaredFields()) {
            if (field.getType() != int.class || Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            int id = field.getInt(programs);
            check(id != 0, "Missing committed program: " + field.getName());
            check(GL20.glIsProgram(id) && GL20.glGetProgrami(id, GL20.GL_LINK_STATUS) != 0,
                    "Committed program was retired: " + field.getName());
            check(ids.add(id), "Program has duplicate owners: " + field.getName());
        }
        return ids;
    }
    private static void retired(Set<Integer> programs) {
        for (int id : programs) check(!GL20.glIsProgram(id), "Program leaked after retirement: " + id);
    }
    private static void lifecycle() throws Exception {
        var programs = new ParticlePrograms();
        try {
            var rejected = new Compiler("dome_contacts.comp");
            check(!rebuild(programs, rejected) && !programs.ready(), "Failed first load became available");
            retired(rejected.created);

            programs.requestRebuild();
            check(programs.needsRebuild(), "Reload request was lost");
            var first = new Compiler(null);
            check(rebuild(programs, first), "Initial complete program set failed");
            check(programs.ready(), "Successful compilation left the engine unavailable");
            check(!programs.needsRebuild(), "Committed program set remained dirty");
            Set<Integer> original = owned(programs);
            check(original.equals(first.created), "Compiled/committed program ownership differs");
            check(programs.domeContacts() != 0 && original.contains(programs.domeContacts()),
                    "Dome contact kernel was not committed");
            programs.configureStatic(131072);

            for (String failure : List.of("dome_contacts.comp", "model.vsh")) {
                var candidate = new Compiler(failure);
                programs.requestRebuild();
                check(!rebuild(programs, candidate), "Incomplete reload was published: " + failure);
                check(programs.ready() && owned(programs).equals(original), "Reload destroyed the working set");
                retired(candidate.created);
            }

            var next = new Compiler(null);
            programs.requestRebuild();
            check(rebuild(programs, next) && programs.ready(), "Successful reload lost availability");
            check(owned(programs).equals(next.created), "Replacement program set was not fully committed");
            retired(original);
            programs.delete();
            check(!programs.ready() && programs.domeContacts() == 0, "Delete retained ready state");
            retired(next.created);
            programs.delete();
            check(GL11.glGetError() == GL11.GL_NO_ERROR, "Program lifecycle caused GL errors");
        } finally { programs.delete(); }
    }

    private static void burnerAllay() throws Exception {
        String version = "#version 450 core\n";
        int program = GpuShaderCompiler.graphics("burner allay", version + body("shaders/particles/burner_allay.vsh"),
                version + body("shaders/particles/burner_allay.fsh"));
        int vao = GL45.glCreateVertexArrays(), texture = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
        int[] buffers = new int[3];
        GL45.glCreateBuffers(buffers);
        try {
            check(GL20.glGetAttribLocation(program, "model") == 3, "Burner instance transform missing");
            check(GL20.glGetAttribLocation(program, "animation") == 7, "Burner GPU dance inputs missing");
            check(GL20.glGetUniformLocation(program, "uAllay") >= 0, "Burner texture missing");
            var mesh = com.iridium126.createmanaindustry.client.particles.engine.AllayModelGeometry.class;
            var vertices = mesh.getDeclaredField("VERTICES");
            vertices.setAccessible(true);
            var indices = mesh.getDeclaredField("INDICES");
            indices.setAccessible(true);
            var vertexData = (float[]) vertices.get(null);
            var indexData = (int[]) indices.get(null);
            GL45.glNamedBufferData(buffers[0], vertexData, GL15.GL_STATIC_DRAW);
            GL45.glNamedBufferData(buffers[1], indexData, GL15.GL_STATIC_DRAW);
            var instances = org.lwjgl.BufferUtils.createFloatBuffer(40);
            new org.joml.Matrix4f().translate(-.48f, -.35f, 0).scale(-1, -1, 1)
                    .translate(0, -1.501f, 0).get(0, instances);
            new org.joml.Matrix4f().translate(.48f, -.35f, 0).rotateY(.61f).scale(-1, -1, 1)
                    .translate(0, -1.501f, 0).get(20, instances);
            instances.put(17, -1).put(36, 1).put(37, 10).put(38, .67f);
            GL45.glNamedBufferData(buffers[2], instances, GL15.GL_STATIC_DRAW);
            GL45.glVertexArrayVertexBuffer(vao, 0, buffers[0], 0, 7 * Float.BYTES);
            GL45.glVertexArrayVertexBuffer(vao, 1, buffers[2], 0, 20 * Float.BYTES);
            GL45.glVertexArrayBindingDivisor(vao, 1, 1);
            GL45.glVertexArrayElementBuffer(vao, buffers[1]);
            int[] widths = {3, 2, 1, 4, 4, 4, 4, 3}, offsets = {0, 3, 5, 0, 4, 8, 12, 16};
            for (int i = 0; i < widths.length; i++) {
                GL45.glEnableVertexArrayAttrib(vao, i);
                GL45.glVertexArrayAttribFormat(vao, i, widths[i], GL11.GL_FLOAT, false, offsets[i] * Float.BYTES);
                GL45.glVertexArrayAttribBinding(vao, i, i < 3 ? 0 : 1);
            }
            var white = org.lwjgl.BufferUtils.createByteBuffer(4).putInt(0, -1);
            GL45.glTextureStorage2D(texture, 1, GL11.GL_RGBA8, 1, 1);
            GL45.glTextureSubImage2D(texture, 0, 0, 0, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, white);
            GL45.glBindTextureUnit(0, texture);
            GL20.glUseProgram(program);
            GL30.glBindVertexArray(vao);
            GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(program, "uViewProjection"), false,
                    new org.joml.Matrix4f().get(new float[16]));
            GL11.glViewport(0, 0, 64, 64);
            GL11.glDisable(GL11.GL_BLEND);
            GL11.glClearColor(0, 0, 0, 0);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
            GL31.glDrawElementsInstanced(GL11.GL_TRIANGLES,
                    com.iridium126.createmanaindustry.client.particles.engine.AllayModelGeometry.BODY_OPAQUE_INDEX_COUNT,
                    GL11.GL_UNSIGNED_INT, 0, 2);
            var pixels = org.lwjgl.BufferUtils.createByteBuffer(64 * 64 * 4);
            GL11.glReadPixels(0, 0, 64, 64, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
            int[] visible = new int[2];
            for (int y = 0; y < 64; y++) for (int x = 0; x < 64; x++)
                if (pixels.get((y * 64 + x) * 4) != 0) visible[x / 32]++;
            check(visible[0] > 40 && visible[1] > 40, "Stationary and moving burner allays were not both drawn");
            check(GL11.glGetError() == GL11.GL_NO_ERROR, "Burner instanced draw produced OpenGL errors");
        } finally {
            GL20.glUseProgram(0);
            GL30.glBindVertexArray(0);
            GL30.glDeleteVertexArrays(vao);
            GL11.glDeleteTextures(texture);
            GL15.glDeleteBuffers(buffers);
            GL20.glDeleteProgram(program);
        }
    }
    public static void main(String[] args) throws Exception {
        try (var errors = GLFWErrorCallback.createPrint(System.err)) {
            errors.set();
            check(GLFW.glfwInit(), "GLFW initialization failed");
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 4);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 5);
            GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
            long window = GLFW.glfwCreateWindow(64, 64, "Particle program lifecycle", 0, 0);
            check(window != 0, "OpenGL 4.5 context unavailable");
            try {
                GLFW.glfwMakeContextCurrent(window);
                GL.createCapabilities();
                System.out.println(GL11.glGetString(GL11.GL_RENDERER) + " / " + GL11.glGetString(GL11.GL_VERSION));
                lifecycle();
                burnerAllay();
                System.out.println("Particle program lifecycle GPU: " + checks + " assertions passed");
            } finally { GpuValidationSupport.close(window); }
        }
    }
}
