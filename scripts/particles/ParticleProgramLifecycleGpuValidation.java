import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.lwjgl.glfw.*;
import org.lwjgl.opengl.*;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import com.iridium126.createmanaindustry.client.particles.emitter.ParticleTypes;
import com.iridium126.createmanaindustry.client.particles.emitter.EmitterPresets;
import com.iridium126.createmanaindustry.client.particles.engine.AllayModelGeometry;
import com.iridium126.createmanaindustry.client.particles.engine.BurnerAllayGpu;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleBuffers;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleAtlas;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleAtlasLayout;
import org.joml.Matrix4f;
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

    private static void coldAtlasUpload() throws Exception {
        int hostTexture = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
        int hostUnpack = GL45.glCreateBuffers();
        int atlas = 0;
        try {
            GL13.glActiveTexture(GL13.GL_TEXTURE3);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, hostTexture);
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, hostUnpack);
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 128);
            var upload = ParticleAtlas.class.getDeclaredMethod("upload", int.class, int.class, java.nio.ByteBuffer.class, int.class);
            upload.setAccessible(true);
            int size = ParticleAtlasLayout.ALLAY_WIDTH;
            var colors = org.lwjgl.BufferUtils.createByteBuffer(size * size * 4);
            for (int i = 0; i < size * size; i++) colors.putInt(-1);
            colors.flip();
            int maxMip = ParticleAtlasLayout.ALLAY_MAX_MIP;
            atlas = (int) upload.invoke(null, size, size, colors, maxMip);
            check(GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE) == GL13.GL_TEXTURE3, "Cold atlas upload changed the active unit");
            check(GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D) == hostTexture, "Cold atlas upload replaced the host binding");
            check(GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING) == hostUnpack
                    && GL11.glGetInteger(GL11.GL_UNPACK_ROW_LENGTH) == 128, "Cold atlas upload leaked unpack state");
            // The next foreign draw changes its own texture filter using the existing binding.
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            check(GL45.glGetTextureParameteri(atlas, GL11.GL_TEXTURE_MIN_FILTER) == GL11.GL_NEAREST_MIPMAP_LINEAR
                    && GL45.glGetTextureParameteri(atlas, GL11.GL_TEXTURE_MAG_FILTER) == GL11.GL_NEAREST,
                    "Foreign draw changed the allay atlas filtering");
            for (int i = 0; i <= maxMip; i++) {
                int levelSize = size >> i;
                check(GL45.glGetTextureLevelParameteri(atlas, i, GL11.GL_TEXTURE_WIDTH) == levelSize,
                        "Missing allay mip " + i);
                var texels = org.lwjgl.BufferUtils.createByteBuffer(levelSize * levelSize * 4);
                GL45.glGetTextureImage(atlas, i, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, texels);
                check(texels.getInt(0) == -1, "Wrong texel in allay mip " + i);
            }
            check(GL45.glGetTextureParameteri(atlas, GL12.GL_TEXTURE_MAX_LEVEL) == maxMip,
                    "Allay atlas can sample past its last aligned mip");
            check(GL11.glGetError() == GL11.GL_NO_ERROR, "Cold atlas upload caused GL errors");
        } finally {
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
            GL11.glDeleteTextures(atlas);
            GL11.glDeleteTextures(hostTexture);
            GL15.glDeleteBuffers(hostUnpack);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
        }
    }

    private static void burnerAllay() throws Exception {
        int program = GpuShaderCompiler.graphics("MODEL", source("shaders/particles/model.vsh"),
                source("shaders/particles/model.fsh"));
        int texture = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
        var gpu = ParticleBuffers.INSTANCE;
        var anchored = BurnerAllayGpu.INSTANCE;
        try {
            check(GL20.glGetAttribLocation(program, "cmi_ModelInstanceKind") == BurnerAllayGpu.INSTANCE_ATTRIBUTE,
                    "MODEL program lost the indirect instance attribute");
            check(gpu.init(1024, 64), "MODEL buffer allocation failed");
            var vertices = AllayModelGeometry.class.getDeclaredField("VERTICES");
            var indices = AllayModelGeometry.class.getDeclaredField("INDICES");
            var opaque = AllayModelGeometry.class.getDeclaredField("OPAQUE_INDEX_COUNT");
            vertices.setAccessible(true);
            indices.setAccessible(true);
            opaque.setAccessible(true);
            gpu.uploadModelGeometry((float[]) vertices.get(null), (int[]) indices.get(null),
                    AllayModelGeometry.BODY_OPAQUE_INDEX_COUNT, opaque.getInt(null));

            // A regular instance uses the exact emitter header that the debug
            // emit command queues. Its instance index lives in the particle pool.
            GL45.glNamedBufferSubData(gpu.particleDrawBufferId(), 0,
                    new float[] {0, -.5f, 0, 1, 0, 0, 0, 0, 1, 1, 1, 1, 1, 20, .1f, 0});
            GL45.glNamedBufferSubData(gpu.emitterBufferId(), 0, EmitterPresets.ALLAY_FLY.packed());
            GL45.glNamedBufferSubData(gpu.sortBuffer(0), 0, new int[] {0, 0});
            int ordinary = gpu.drawIndirectBuffer();
            GL45.glNamedBufferSubData(ordinary, 2L * ParticleBuffers.INDIRECT_STRIDE + 4, new int[] {1});
            GL45.glNamedBufferSubData(ordinary, 4L * ParticleBuffers.INDIRECT_STRIDE + 4, new int[] {1});

            var white = org.lwjgl.BufferUtils.createByteBuffer(4).put(new byte[] {-1, -1, -1, (byte) 192}).flip();
            GL45.glTextureStorage2D(texture, 1, GL11.GL_RGBA8, 1, 1);
            GL45.glTextureSubImage2D(texture, 0, 0, 0, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, white);
            GL45.glBindTextureUnit(1, texture);
            GL20.glUseProgram(program);
            BurnerAllayGpu.setSampler(program);
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "uSprite"), 1);
            GL20.glUniform1f(GL20.glGetUniformLocation(program, "uFadeDist"), 128);
            GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(program, "ModelViewMat"), false,
                    new Matrix4f().get(new float[16]));
            GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(program, "ProjMat"), false,
                    new Matrix4f().get(new float[16]));
            gpu.bindModelDrawInputs(gpu.sortBuffer(0));
            GL11.glViewport(0, 0, 64, 64);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glClearColor(0, 0, 0, 0);

            anchored.begin(1);
            anchored.add(burnerPose(-.72f, 0).scale(.65f), .5f, -1, 0);
            anchored.add(burnerPose(.72f, .61f).scale(.65f), 1, 10, .67f);
            check(anchored.prepare(1, ordinary), "Combined command list was not published");
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
            anchored.drawAll();
            var combined = visibleThirds();
            check(combined[0] > 25 && combined[1] > 25 && combined[2] > 25,
                    "Combined draw lost idle, ordinary or moving dancing MODEL: " + Arrays.toString(combined));

            check(anchored.prepare(1, 0), "Burner-only command list was not published");
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
            anchored.drawAll();
            var alone = visibleThirds();
            check(alone[0] == combined[0] && alone[1] == 0 && alone[2] == combined[2],
                    "Burner-only scene changed transform or replayed an ordinary MODEL: " + Arrays.toString(alone));

            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
            GL11.glEnable(GL11.GL_SCISSOR_TEST);
            GL11.glScissor(0, 0, 21, 64);
            GL11.glClearDepth(.05);
            GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
            GL11.glClearDepth(1);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            anchored.drawBody();
            anchored.drawGhost();
            var depth = visibleThirds();
            check(depth[0] == 0 && depth[2] == alone[2], "Iris-style segment submission lost depth or ghost geometry");
            anchored.begin(2);
            check(!anchored.prepare(2, ordinary), "Previous-frame burners leaked through an empty frame");
            BurnerAllayGpu.reset();
            check(!anchored.pending(1), "Reload retained old anchored MODEL rows");
            check(GL11.glGetError() == GL11.GL_NO_ERROR, "Combined MODEL draw produced OpenGL errors");
            if (Boolean.getBoolean("cmi.burner.benchmark")) benchmarkBurners(gpu, program, ordinary);
        } finally {
            BurnerAllayGpu.reset();
            gpu.free();
            GL20.glUseProgram(0);
            GL30.glBindVertexArray(0);
            GL11.glDeleteTextures(texture);
            GL20.glDeleteProgram(program);
        }
    }

    private static Matrix4f burnerPose(float x, float yaw) {
        return new Matrix4f().translation(x, -.5f, 0).rotateY(yaw)
                .scale(-.85f, -.85f, .85f).translate(0, -1.501f, 0);
    }

    private static int[] visibleThirds() {
        var pixels = org.lwjgl.BufferUtils.createByteBuffer(64 * 64 * 4);
        GL11.glReadPixels(0, 0, 64, 64, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
        var visible = new int[3];
        for (int y = 0; y < 64; y++) {
            for (int x = 0; x < 64; x++) {
                if (pixels.get((y * 64 + x) * 4) == 0) continue;
                if (x < 20) visible[0]++;
                else if (x >= 28 && x < 36) visible[1]++;
                else if (x >= 44) visible[2]++;
            }
        }
        return visible;
    }

    /** Render-thread microbenchmark with the vanilla fallback mesh path and a fixed pose. */
    private static void benchmarkBurners(ParticleBuffers gpu, int modelProgram, int ordinary) {
        var anchored = BurnerAllayGpu.INSTANCE;
        var model = new net.minecraft.client.model.AllayModel(net.minecraft.client.model.AllayModel.createBodyLayer().bakeRoot());
        var format = com.mojang.blaze3d.vertex.DefaultVertexFormat.NEW_ENTITY;
        var pose = new com.mojang.blaze3d.vertex.PoseStack();
        int cpuProgram = GpuShaderCompiler.graphics("vanilla MODEL vertex upload benchmark",
                "#version 450 core\nlayout(location=0) in vec3 pos; void main(){gl_Position=vec4(pos,1);}",
                "#version 450 core\nout vec4 color; void main(){color=vec4(1);}");
        int vao = GL45.glCreateVertexArrays(), vertex = GL45.glCreateBuffers(), indices = GL45.glCreateBuffers();
        try (var meshData = new com.mojang.blaze3d.vertex.ByteBufferBuilder(1 << 20)) {
            GL45.glVertexArrayVertexBuffer(vao, 0, vertex, 0, format.getVertexSize());
            GL45.glVertexArrayAttribFormat(vao, 0, 3, GL11.GL_FLOAT, false, 0);
            GL45.glEnableVertexArrayAttrib(vao, 0);
            GL45.glVertexArrayElementBuffer(vao, indices);
            int[] quads = new int[128 * 7 * 6 * 6];
            for (int i = 0; i < quads.length / 6; i++) {
                int v = i * 4, j = i * 6;
                quads[j] = v; quads[j + 1] = v + 1; quads[j + 2] = v + 2;
                quads[j + 3] = v + 2; quads[j + 4] = v + 3; quads[j + 5] = v;
            }
            GL45.glNamedBufferData(indices, quads, GL15.GL_STATIC_DRAW);
            System.out.println("burners,vanilla_mesh_cpu_p50_us,vanilla_mesh_cpu_p95_us,merged_cpu_p50_us,merged_cpu_p95_us,baseline_submits,merged_submits");
            long token = 1000;
            for (int count : new int[] {0, 1, 8, 32, 128}) {
                var transforms = new Matrix4f[count];
                for (int i = 0; i < count; i++) {
                    transforms[i] = burnerPose((i % 16 - 7.5f) * .1f, (i % 4) * .17f)
                            .translate(0, -(i / 16) * .06f, 0);
                }
                long[][] samples = new long[2][250];
                for (int sample = -100; sample < samples[0].length; sample++) {
                    for (int pass = 0; pass < 2; pass++) {
                        int mode = (sample + pass) & 1;
                        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
                        GL11.glFinish(); // Bound queue depth outside the measured CPU interval.
                        long start = System.nanoTime();
                        GL20.glUseProgram(modelProgram);
                        gpu.bindModelDrawInputs(gpu.sortBuffer(0));
                        if (mode == 0 || count == 0) {
                            gpu.drawModelSegments();
                            if (count != 0) {
                                var builder = new com.mojang.blaze3d.vertex.BufferBuilder(meshData,
                                        com.mojang.blaze3d.vertex.VertexFormat.Mode.QUADS, format);
                                for (var transform : transforms) {
                                    pose.last().pose().set(transform);
                                    model.renderToBuffer(pose, builder, 0xf000f0, 0, -1);
                                }
                                try (var mesh = builder.buildOrThrow()) {
                                    GL45.glNamedBufferData(vertex, mesh.vertexBuffer(), GL15.GL_STREAM_DRAW);
                                    GL20.glUseProgram(cpuProgram);
                                    GL30.glBindVertexArray(vao);
                                    GL11.glDrawElements(GL11.GL_TRIANGLES, mesh.drawState().indexCount(), GL11.GL_UNSIGNED_INT, 0);
                                }
                            }
                        } else {
                            anchored.begin(++token);
                            for (var transform : transforms) anchored.add(transform, .5f, -1, 0);
                            if (!anchored.prepare(token, ordinary)) throw new AssertionError("Benchmark MODEL upload failed");
                            anchored.drawAll();
                        }
                        long elapsed = System.nanoTime() - start;
                        if (sample >= 0) samples[mode][sample] = elapsed;
                    }
                }
                Arrays.sort(samples[0]);
                Arrays.sort(samples[1]);
                System.out.printf(Locale.ROOT, "%d,%.2f,%.2f,%.2f,%.2f,%d,1%n", count,
                        samples[0][125] / 1000., samples[0][237] / 1000.,
                        samples[1][125] / 1000., samples[1][237] / 1000., count == 0 ? 1 : 2);
            }
            check(GL11.glGetError() == GL11.GL_NO_ERROR, "MODEL benchmark produced OpenGL errors");
        } finally {
            GL20.glDeleteProgram(cpuProgram);
            GL30.glDeleteVertexArrays(vao);
            GL15.glDeleteBuffers(new int[] {vertex, indices});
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
                coldAtlasUpload();
                burnerAllay();
                System.out.println("Particle program lifecycle GPU: " + checks + " assertions passed");
            } finally { GpuValidationSupport.close(window); }
        }
    }
}
