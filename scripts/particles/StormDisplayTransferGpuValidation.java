package com.iridium126.createmanaindustry.client.particles.engine.spatial;

import com.iridium126.createmanaindustry.content.allaystorm.DomeGatherState;
import com.iridium126.createmanaindustry.client.allaystorm.StormCollisionPages;
import com.iridium126.createmanaindustry.client.allaystorm.StormTerrainEdits;
import com.iridium126.createmanaindustry.client.allaystorm.StormMovingTerrain;
import com.iridium126.createmanaindustry.client.allaystorm.StormMovingTerrainFixture;
import com.iridium126.createmanaindustry.content.allaystorm.HelixGatherFrame;
import com.iridium126.createmanaindustry.content.allaystorm.HelixTemplate;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnPacket;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import com.iridium126.createmanaindustry.infrastructure.config.StormSimulationBackend;
import com.iridium126.createmanaindustry.infrastructure.config.StormSimulationGpu;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.AABB;
import com.iridium126.createmanaindustry.content.allaystorm.StormIdentity;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets;
import org.lwjgl.BufferUtils;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GL45;
import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.*;

public final class StormDisplayTransferGpuValidation {
    private static final int CAPACITY = 16;
    private static final int MEMBERS = 2;
    private static final int COLUMN_BYTES = STORM_COLUMN_MEMBERS * STORM_DISPLAY_COLUMN_BYTES;
    private static final int COLUMN_BASE = STORM_DISPLAY_HEADER_BYTES + CAPACITY * STORM_DISPLAY_RECORD_BYTES;
    private static final int HIGH_COLUMN = STORM_COLUMN_SLOTS - 1;
    private static final String MISSING = "GPU-00000000-0000-0000-0000-000000000000";

    public static void main(String[] args) throws Exception {
        check(GLFW.glfwInit(), "GLFW initialization");
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 4);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 5);
        long window = GLFW.glfwCreateWindow(32, 32, "Storm display transfer", 0, 0);
        check(window != 0, "OpenGL context");
        try {
            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();
            System.out.println("GL_RENDERER=" + GL11.glGetString(GL11.GL_RENDERER));
            String adapter=List.of(args).stream().filter(arg->arg.startsWith("--dxr-adapter="))
                    .map(arg->arg.substring("--dxr-adapter=".length())).findFirst().orElse("");
            if (List.of(args).contains("--renderer-only")) return;
            if (List.of(args).contains("--probe-trace") || List.of(args).contains("--helix-only")) {
                boolean dxr=List.of(args).contains("--dxr");
                String device=dxr?StormGpuDevices.discoverDxr().stream()
                        .filter(gpu->adapter.isEmpty()||gpu.selection().label().equalsIgnoreCase(adapter))
                        .findFirst().orElseThrow().selection().uuid():StormGpuDevices.discoverCuda().getFirst().uuid();
                if (List.of(args).contains("--helix-only")) validateNativeSpear(new StormControlNative(dxr),device);
                else traceProbes(new StormControlNative(dxr),device);
                return;
            }
            if (List.of(args).contains("--interaction-only")) {
                validatePartitionContact();
                validatePickingCenter();
                validateInteractionSampler();
                validateOpenGlInteractionMotion();
                validateOpenGlRitual();
                boolean dxr = List.of(args).contains("--dxr");
                var device = dxr ? StormGpuDevices.discoverDxr().stream()
                        .filter(gpu -> adapter.isEmpty() || gpu.selection().label().equalsIgnoreCase(adapter))
                        .findFirst().orElseThrow().selection().uuid() : StormGpuDevices.discoverCuda().getFirst().uuid();
                validatePositionRotation(new StormControlNative(dxr), device);
                validateInteractionMotion(new StormControlNative(dxr), device);
                validateNativeRitual(new StormControlNative(dxr), device);
                return;
            }
            if (List.of(args).contains("--geode-pressure") || List.of(args).contains("--shaft-pressure")) {
                boolean dxr=List.of(args).contains("--dxr");
                var device=dxr?StormGpuDevices.discoverDxr().stream()
                        .filter(gpu->adapter.isEmpty()||gpu.selection().label().equalsIgnoreCase(adapter))
                        .findFirst().orElseThrow().selection().uuid():StormGpuDevices.discoverCuda().getFirst().uuid();
                if (List.of(args).contains("--shaft-pressure")) benchmarkShaftRelease(new StormControlNative(dxr),device);
                else benchmarkGeodePursuit(new StormControlNative(dxr),device);
                return;
            }
            if (List.of(args).contains("--dxr-birth")) {
                verifyDxrBirthAtCapacity(adapter);
                return;
            }
            boolean geodes = List.of(args).contains("--geode-only");
            boolean moving = List.of(args).contains("--moving-only");
            if (geodes || moving || List.of(args).contains("--ring-only")) {
                validateStagedGameplay(List.of(args).contains("--dxr"),geodes,moving,adapter);
                return;
            }
            validateOpenGlStatus();
            if (List.of(args).contains("--dxr")) {
                validateDxr();
                return;
            }
            var devices = StormGpuDevices.discoverCuda();
            check(!devices.isEmpty(), "CUDA device enumeration");
            String sameAdapter = SpatialNative.stormOpenGlCudaUuid();
            String device = sameAdapter != null ? sameAdapter : devices.getFirst().uuid();
            System.out.println("CUDA_DEVICE=" + devices.stream().filter(gpu -> gpu.uuid().equals(device)).findFirst().orElseThrow().model());
            try (var staged = new StormStagedDisplay(CAPACITY)) {
                try {
                    SpatialNative.createStagedStormControl(CAPACITY, MISSING, staged.mappings, 2);
                    throw new AssertionError("Missing CUDA UUID resolved to another adapter");
                } catch (IllegalStateException expected) {
                    check(expected.getMessage().contains("unavailable"), "Missing CUDA device diagnostics");
                }
                var stagedResult = exercise(new StormControlNative(false), SpatialNative.createStagedStormControl(CAPACITY, device, staged.mappings, 2),
                        0, staged, null, null);
                if (sameAdapter != null) {
                    long bridge = SpatialNative.createStormDisplayBuffers(COLUMN_BASE + STORM_COLUMN_SLOTS * COLUMN_BYTES, RT_SLOTS);
                    var sharedResult = exercise(new StormControlNative(false), SpatialNative.createStormControl(CAPACITY, bridge, 2), bridge, null, null, null);
                    check(stagedResult.equals(sharedResult), "Staged and shared display records differ");
                    validateOptixQueryTiming();
                }
            }
            check(GL11.glGetError() == GL11.GL_NO_ERROR, "OpenGL display lifecycle error");
            System.out.println("Storm display transfer passed (" + (sameAdapter == null ? "cross-adapter" : "staged/shared parity") + ")");
        } finally {
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
        }
    }

    private static int interactionProgram(String name) {
        return interactionProgram(name, java.util.function.UnaryOperator.identity());
    }

    private static int interactionProgram(String name, java.util.function.UnaryOperator<String> entry) {
        var source = com.iridium126.createmanaindustry.client.particles.engine.ParticleShaderSource.loadParticle(
                name, path -> {
                    try {
                        var text = Files.readString(Path.of("src/main/resources/assets/createmanaindustry", path));
                        for (String phase : List.of("spawn", "update")) {
                            String hook = "#pragma cmi_types " + phase;
                            if (text.contains(hook)) text = text.replace(hook,
                                    com.iridium126.createmanaindustry.client.particles.emitter.ParticleTypes.shaderHooks(phase));
                        }
                        return text;
                    }
                    catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
                });
        return com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler.compute(
                name, "#version 450 core\n"
                        + com.iridium126.createmanaindustry.client.particles.engine.ParticlePrograms.commonPrelude() + entry.apply(source));
    }

    private static void validateOpenGlRitual() {
        int program = interactionProgram("emit.comp");
        int[] buffers = new int[6];
        GL45.glCreateBuffers(buffers);
        int population = 1024, stamp = 3;
        try {
            var center = new Vec3(0, 64, 0);
            var commands = new com.iridium126.createmanaindustry.client.particles.emitter.EmitCommandWriter();
            commands.members(0, population, center, 0, true);
            commands.basic(1, 250, Vec3.ZERO, 0);
            commands.limitParticles(population, 0, population);
            check(commands.size() == 1 && commands.particles() == population, "Ritual command split under emission pressure");
            GL45.glNamedBufferData(buffers[0], (long) population * 64, GL15.GL_DYNAMIC_COPY);
            GL45.glNamedBufferData(buffers[1], BufferUtils.createByteBuffer(16), GL15.GL_DYNAMIC_COPY);
            GL45.glNamedBufferData(buffers[2], commands.encode(1), GL15.GL_STATIC_DRAW);
            GL45.glNamedBufferData(buffers[3],
                    com.iridium126.createmanaindustry.client.allaystorm.AllayStormSpec.packedHeader(4, center), GL15.GL_STATIC_DRAW);
            var overrides = BufferUtils.createByteBuffer((131072 + population) * 32);
            for (int member : new int[]{0, 511}) {
                int offset = (131072 + member) * 32;
                overrides.putFloat(offset, 20 + member).putFloat(offset + 4, 65)
                        .putFloat(offset + 8, 2).putInt(offset + 12, stamp).putFloat(offset + 28, 2);
            }
            GL45.glNamedBufferData(buffers[4], overrides, GL15.GL_STATIC_DRAW);
            GL45.glNamedBufferData(buffers[5], 16, GL15.GL_DYNAMIC_COPY);
            int[] slots = {1, 3, 4, 5, BINDING_CORRECTION_BB, 0};
            for (int i = 0; i < slots.length; i++) {
                int binding = com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler.storageBinding(program, slots[i]);
                GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, binding, buffers[i]);
            }
            GL20.glUseProgram(program);
            GL30.glUniform1ui(GL20.glGetUniformLocation(program, "uCapacity"), population);
            GL30.glUniform1ui(GL20.glGetUniformLocation(program, "uTotalSpawn"), population);
            GL30.glUniform1ui(GL20.glGetUniformLocation(program, "uEmitCount"), 1);
            GL30.glUniform1ui(GL20.glGetUniformLocation(program, "uRitualMode"), 1);
            GL30.glUniform1ui(GL20.glGetUniformLocation(program, "uStormMotionStamp"), stamp);
            GL43.glDispatchCompute(population / 64, 1, 1);
            GL42.glMemoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
            var counter = BufferUtils.createByteBuffer(16);
            GL45.glGetNamedBufferSubData(buffers[1], 0, counter);
            check(counter.getInt(0) == population, "OpenGL first ritual commit did not contain all members");
            var rows = BufferUtils.createByteBuffer(population * 64);
            GL45.glGetNamedBufferSubData(buffers[0], 0, rows);
            var members = new java.util.BitSet();
            for (int row = 0; row < population; row++) {
                int offset = row * 64;
                int member = (int) rows.getFloat(offset + 12) - 1;
                check(member >= 0 && member < population && !members.get(member), "Invalid ritual identity");
                members.set(member);
                float x = rows.getFloat(offset), z = rows.getFloat(offset + 8);
                if (member == 0 || member == 511) {
                    check(x == 20 + member && z == 2 && rows.getFloat(offset + 4) == 65,
                            "Imported allay missed its OpenGL launch origin");
                } else {
                    check(Math.hypot(x, z) >= 4, "Unfilled ritual member did not start on the growth ring");
                }
            }
            check(GL11.glGetError() == GL11.GL_NO_ERROR, "OpenGL ritual error");
            System.out.println("OpenGL committed all 1024 ritual births with explicit origins and growth ring");
        } finally {
            GL20.glUseProgram(0);
            GL15.glDeleteBuffers(buffers);
            GL20.glDeleteProgram(program);
        }
    }

    private static void validateInteractionSampler() {
        int program = interactionProgram("storm_interaction.comp");
        int[] buffers = new int[5];
        GL45.glCreateBuffers(buffers);
        try {
            int members = 620, header = 16 * Integer.BYTES;
            var pool = BufferUtils.createByteBuffer(members * 64);
            for (int i = 0; i < members; i++) {
                int offset = i * 64;
                float x = i == 0 ? 2 : i < 610 ? 5 : 12;
                pool.putFloat(offset, x).putFloat(offset + 12, i + 1).putFloat(offset + 16, i == 0 ? 7 : 0);
                pool.putFloat(offset + 52, i == 619 ? 0 : 20);
            }
            var emitters = BufferUtils.createByteBuffer(19 * 16).putFloat(18 * 16, 2);
            GL45.glNamedBufferData(buffers[0], pool, GL15.GL_STATIC_DRAW);
            GL45.glNamedBufferData(buffers[1], new int[]{members, 0, 0, 0}, GL15.GL_STATIC_DRAW);
            GL45.glNamedBufferData(buffers[2], emitters, GL15.GL_STATIC_DRAW);
            GL45.glNamedBufferData(buffers[3], 32, GL15.GL_STATIC_DRAW);
            GL45.glNamedBufferData(buffers[4], BufferUtils.createByteBuffer(header + 512 * 32), GL15.GL_DYNAMIC_COPY);
            GL43.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, BINDING_PARTICLE_BB_READ, buffers[0]);
            GL43.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, BINDING_COUNTER_BB, buffers[1]);
            GL43.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, BINDING_EMITTER_BB, buffers[2]);
            GL43.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, BINDING_POPULATION_READ_BB, buffers[3]);
            GL43.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, BINDING_STORMPOS_BB, buffers[4]);
            GL20.glUseProgram(program);
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "uRegions"), 3);
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "uPerRegion"), 170);
            for (int i = 0; i < 3; i++) {
                float min = i == 0 ? 1 : i == 1 ? 0 : 11;
                float max = i == 0 ? 3 : i == 1 ? 10 : 13;
                GL20.glUniform3f(GL20.glGetUniformLocation(program, "uMin[" + i + "]"), min, -1, -1);
                GL20.glUniform3f(GL20.glGetUniformLocation(program, "uMax[" + i + "]"), max, 1, 1);
            }
            GL43.glDispatchCompute((members + 63) / 64, 1, 1);
            GL42.glMemoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
            var result = BufferUtils.createByteBuffer(header + 512 * 32);
            GL45.glGetNamedBufferSubData(buffers[4], 0, result);
            check(result.getInt(0) == 1 && result.getInt(4) == 609 && result.getInt(8) == 9, "GPU region priority/corpse count");
            check(result.getInt(header) == 0 && result.getFloat(header + 4) == 2
                    && result.getFloat(header + 16) == 7, "Committed position/velocity row");
            var seen = new java.util.HashSet<Integer>();
            check(seen.add(result.getInt(header)), "First sample");
            for (int i = 0; i < 170; i++)
                check(seen.add(result.getInt(header + (170 + i) * 32)), "Duplicate from overlapping sampling regions");
            for (int i = 0; i < 9; i++)
                check(seen.add(result.getInt(header + (340 + i) * 32)), "Duplicate or overflow overwrote next region");
            GL45.glClearNamedBufferData(buffers[4], GL30.GL_R32UI, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_INT,
                    (java.nio.IntBuffer) null);
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "uRegions"), 0);
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "uPerRegion"), 1);
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "uMembers"), 2);
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "uMember[0]"), 612);
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "uMember[1]"), 619);
            GL43.glDispatchCompute((members + 63) / 64, 1, 1);
            GL42.glMemoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
            GL45.glGetNamedBufferSubData(buffers[4], 0, result);
            check(result.getInt(0) == 1 && result.getInt(4) == 0 && result.getInt(header) == 612,
                    "GPU identity demand missed a living member or selected a corpse");
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "uMembers"), 0);
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "uRegions"), 1);
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "uPerRegion"), 256);
            GL20.glUniform3f(GL20.glGetUniformLocation(program, "uMin[0]"), 1, -4, -4);
            GL20.glUniform3f(GL20.glGetUniformLocation(program, "uMax[0]"), 9, 4, 4);
            var covered = new java.util.BitSet();
            int pass = GL20.glGetUniformLocation(program, "uPriorityPass");
            for (int bucket = 1; bucket <= 8; bucket++) {
                GL45.glClearNamedBufferData(buffers[4], GL30.GL_R32UI, GL30.GL_RED_INTEGER,
                        GL11.GL_UNSIGNED_INT, (java.nio.IntBuffer) null);
                for (int direction : new int[]{1, -1}) {
                    GL20.glUniform1i(pass, direction * bucket);
                    GL43.glDispatchCompute((members + 63) / 64, 1, 1);
                    GL42.glMemoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT | GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
                }
                GL45.glGetNamedBufferSubData(buffers[4], 0, result);
                check(result.getInt(0) == 610, "Visual passes must partition candidates");
                seen.clear();
                for (int i = 0; i < 256; i++) {
                    int member = result.getInt(header + i * 32);
                    check(member >= 0 && member < 610 && seen.add(member), "Invalid visual rotation row");
                    covered.set(member);
                }
                for (int member = 0; member < 610; member++)
                    if (((member * 0x9e3779b1) >>> 29) == bucket - 1)
                        check(seen.contains(member), "Priority bucket starved");
            }
            check(covered.cardinality() == 610, "Incomplete rotation coverage");
            // Simulate two players. Empty regions must lend their share of the wire budget.
            GL45.glClearNamedBufferData(buffers[4], GL30.GL_R32UI, GL30.GL_RED_INTEGER,
                    GL11.GL_UNSIGNED_INT, (java.nio.IntBuffer) null);
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "uRegions"), 2);
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "uPerRegion"), 128);
            GL20.glUniform3f(GL20.glGetUniformLocation(program, "uMin[1]"), 51, -4, -4);
            GL20.glUniform3f(GL20.glGetUniformLocation(program, "uMax[1]"), 59, 4, 4);
            for (int direction : new int[]{1, -1}) {
                GL20.glUniform1i(pass, direction);
                GL43.glDispatchCompute((members + 63) / 64, 1, 1);
                GL42.glMemoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT | GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
            }
            GL45.glGetNamedBufferSubData(buffers[4], 0, result);
            check(result.getInt(4) == 0 && result.getInt(60) == 482, "Incorrect visual overflow count");
            seen.clear();
            for (int i = 0; i < 128; i++) {
                check(seen.add(result.getInt(header + i * 32)), "Duplicate reserved row");
                check(seen.add(result.getInt(header + (256 + i) * 32)), "Duplicate borrowed row");
            }
            System.out.println("OpenGL rotation passed: 610 candidates across eight capped snapshots");
            System.out.println("OpenGL interaction sampling passed: position, velocity, priority, deduplication and regional bounds");
        } finally {
            GL20.glUseProgram(0);
            GL15.glDeleteBuffers(buffers);
            GL20.glDeleteProgram(program);
        }
    }

    private static void validatePartitionContact() {
        GL20.glDeleteProgram(interactionProgram("wavecontact.comp"));
        int program = interactionProgram("wavecontact.comp", source -> "#define main waveContactMain\n" + source + """

                #undef main
                void main() {
                    if (gl_GlobalInvocationID.x != 0u) return;
                    // A fast movement sample can end beyond the entire box, on the player's side.
                    cmiContactAppend(0u, 7u, 1u, vec3(-4, .5, .5), vec3(1, .5, .5), 1.);
                    // A member on the player's side must still get the per-attack report slot.
                    cmiContactAppend(0u, 7u, 2u, vec3(2, .5, .5), vec3(1, .5, .5), 1.);
                    // A path along the lower face keeps its report even with a matching swept box.
                    cmiContactAppend(1u, 8u, 3u, vec3(-4, 0, .5), vec3(1, 0, .5), 1.);
                    vec3 from=vec3(-4, .5, .5);
                    vec3 end=cmiPartitionMove(from,vec3(1, .5, .5),1.,uStormPartitions);
                    vec3 farTarget=vec3(1, .5, .5), nearTarget=vec3(-2.3, .5, .5);
                    float alpha;
                    if(cmiContactMovingHit(from,end,farTarget,farTarget,CONTACT_R,vec2(0,1),alpha))
                        cmiContactAppend(2u, 9u, 4u, from, mix(from,end,alpha), 1.);
                    if(cmiContactMovingHit(from,end,nearTarget,nearTarget,CONTACT_R,vec2(0,1),alpha))
                        cmiContactAppend(3u, 10u, 5u, from, mix(from,end,alpha), 1.);
                }
                """);
        int[] buffers = new int[3];
        GL45.glCreateBuffers(buffers);
        try {
            long rows = 131072 * 32L * 3;
            int fieldCount = 129;
            var fields = BufferUtils.createByteBuffer(fieldCount * 32);
            for (int i = 0; i < fieldCount; i++) {
                int offset = i * 32;
                // These fields share the local field's X interval but are remote in Y.
                float y = i == fieldCount - 1 ? 0 : 8 + i * 2;
                fields.putFloat(offset, -2).putFloat(offset + 4, y)
                        .putFloat(offset + 16, -1).putFloat(offset + 20, y + 1).putFloat(offset + 24, 1);
            }
            GL45.glNamedBufferData(buffers[0], rows + fields.capacity(), GL15.GL_DYNAMIC_COPY);
            GL45.glNamedBufferSubData(buffers[0], rows, fields);
            GL45.glNamedBufferData(buffers[1], BufferUtils.createByteBuffer(84), GL15.GL_DYNAMIC_COPY);
            GL45.glNamedBufferData(buffers[2], BufferUtils.createByteBuffer(16), GL15.GL_DYNAMIC_COPY);
            GL43.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, BINDING_CORRECTION_BB, buffers[0]);
            GL43.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, BINDING_WAVECONTACT_BB, buffers[1]);
            GL43.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, BINDING_WAVE_STAMP_BB, buffers[2]);
            GL20.glUseProgram(program);
            int partitionCount = GL20.glGetUniformLocation(program, "uStormPartitions");
            var result = BufferUtils.createByteBuffer(84);
            for (int count : new int[] {fieldCount, fieldCount - 1, 0}) {
                GL20.glUniform1i(partitionCount, count);
                GL45.glNamedBufferSubData(buffers[1], 0, result.putInt(0, 0));
                GL45.glNamedBufferSubData(buffers[2], 0, BufferUtils.createByteBuffer(16));
                GL43.glDispatchCompute(1, 1, 1);
                GL42.glMemoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
                GL45.glGetNamedBufferSubData(buffers[1], 0, result);
                int expectedMember = count == fieldCount ? 2 : 1;
                check(result.getFloat(4) == expectedMember && result.getFloat(24) == 3,
                        "Partition broad phase dropped a same-side or tangent contact, or admitted a crossing");
                if (count == fieldCount) {
                    check(result.getInt(0) == 3 && result.getFloat(44) == 5,
                            "Clipped motion must retain near-side contact and skip the unreachable far target");
                } else {
                    check(result.getInt(0) == 4 && result.getFloat(44) == 4 && result.getFloat(64) == 5,
                            "A remote or absent Partition altered contacts along the motion");
                }
            }
            check(GL11.glGetError() == GL11.GL_NO_ERROR, "OpenGL Partition contact fixture state");
            System.out.println("Partition contact rejected an outside-to-outside sweep and retained the same-side report");
        } finally {
            GL20.glUseProgram(0);
            GL15.glDeleteBuffers(buffers);
            GL20.glDeleteProgram(program);
        }
    }

    private static void validatePickingCenter() {
        int program = interactionProgram("capture.comp");
        int[] bindings = {BINDING_INDIRECT_BB, BINDING_SORTWRITE_BINDING, BINDING_COUNTER_BB,
                BINDING_PARTICLE_BB_WRITE, BINDING_EMITTER_BB, BINDING_HIT_BB, BINDING_IDENTITY_BB};
        int[] buffers = new int[bindings.length];
        GL45.glCreateBuffers(buffers);
        try {
            ByteBuffer[] data = {
                    BufferUtils.createByteBuffer(com.iridium126.createmanaindustry.client.particles.engine.ParticleBuffers.INDIRECT_UINTS * 4),
                    BufferUtils.createByteBuffer(8), BufferUtils.createByteBuffer(16).putInt(0, 1),
                    BufferUtils.createByteBuffer(64).putFloat(0, 8.25f).putFloat(4, 65).putFloat(8, -2).putFloat(12, 1)
                            .putFloat(52, 20),
                    BufferUtils.createByteBuffer(320).putFloat(5 * 16 + 8, .5f).putFloat(5 * 16 + 12, .5f)
                            .putFloat(18 * 16, 1),
                    BufferUtils.createByteBuffer(32).putFloat(0, 1.02f),
                    BufferUtils.createByteBuffer(4)
            };
            for (int i = 0; i < buffers.length; i++) {
                GL45.glNamedBufferData(buffers[i], data[i], GL15.GL_DYNAMIC_COPY);
                GL43.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, bindings[i], buffers[i]);
            }
            GL20.glUseProgram(program);
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "uHitResolved"), 1);
            GL43.glDispatchCompute(1, 1, 1);
            GL42.glMemoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
            var hit = data[5];
            GL45.glGetNamedBufferSubData(buffers[5], 0, hit);
            check(hit.getInt(0) >>> 22 == 32 && hit.getInt(8) == 0, "Storm hit key or identity changed");
            check(hit.getFloat(16) == 8.25f && hit.getFloat(20) > 65 && hit.getFloat(20) < 66
                    && hit.getFloat(24) == -2, "Storm pick did not publish the member center alongside the rounded distance");
            check(GL11.glGetError() == GL11.GL_NO_ERROR, "OpenGL pick fixture state");
            System.out.println("Storm pick preserved the member center alongside the quantized ray hit");
        } finally {
            GL20.glUseProgram(0);
            GL15.glDeleteBuffers(buffers);
            GL20.glDeleteProgram(program);
        }
    }

    private static void validateOpenGlInteractionMotion() {
        int program = interactionProgram("update_storm_gl.comp");
        com.iridium126.createmanaindustry.client.gpu.shader.GpuProgramContract.installSamplers(program);
        int[] bindings = {BINDING_PARTICLE_BB_READ, BINDING_PARTICLE_BB_WRITE, BINDING_COUNTER_BB,
                BINDING_EMITTER_BB, BINDING_PREVCOUNTER_BINDING, BINDING_GRID_BB, BINDING_DAMAGE_BB,
                BINDING_PLAYERS_BB, BINDING_CORRECTION_BB, BINDING_MEMBERMAP_BB, BINDING_POPULATION_READ_BB};
        int[] buffers = new int[bindings.length];
        GL45.glCreateBuffers(buffers);
        int parameters = GL45.glCreateBuffers();
        long motionOffset = 131072 * 32L, traitOffset = motionOffset * 2, partitionOffset = motionOffset * 3;
        try {
            var input = BufferUtils.createByteBuffer(64).putFloat(4, 65).putFloat(8, 1)
                    .putFloat(12, 1).putFloat(52, 20);
            var emitter = BufferUtils.createByteBuffer(320).putFloat(7 * 16, 2)
                    .putFloat(18 * 16, 2).putFloat(18 * 16 + 4, 8).putFloat(18 * 16 + 12, 6)
                    .putFloat(19 * 16 + 4, 64);
            ByteBuffer[] data = {input, BufferUtils.createByteBuffer(64), BufferUtils.createByteBuffer(16), emitter,
                    BufferUtils.createByteBuffer(16).putInt(0, 1),
                    BufferUtils.createByteBuffer((com.iridium126.createmanaindustry.client.particles.engine.ParticleBuffers.GRID_TABLE + 1) * 4),
                    BufferUtils.createByteBuffer(16), BufferUtils.createByteBuffer(16),
                    BufferUtils.createByteBuffer((int) partitionOffset + 32), BufferUtils.createByteBuffer(4),
                    BufferUtils.createByteBuffer(48).putInt(0, 1).putInt(4, 1).putInt(8, 1).putInt(12, 3)
                            .putInt(16, 1).putInt(24, 1).putInt(28, 1)};
            for (int i = 0; i < buffers.length; i++) {
                GL45.glNamedBufferData(buffers[i], data[i], GL15.GL_DYNAMIC_COPY);
                GL43.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, bindings[i], buffers[i]);
            }
            var command = BufferUtils.createByteBuffer(32).putFloat(0, 40).putFloat(4, 65).putFloat(8, 1)
                    .putInt(12, 17).putFloat(16, 20).putFloat(28, 1);
            GL45.glNamedBufferSubData(buffers[8], motionOffset, command);
            GL45.glNamedBufferData(parameters, BufferUtils.createByteBuffer(48).putInt(0, 1).putInt(4, -1)
                    .putFloat(16, .05f), GL15.GL_STATIC_DRAW);
            GL43.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, SIMULATION_PARAMETERS_BINDING, parameters);
            GL20.glUseProgram(program);
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "uPopulationReadEnabled"), 1);
            GL30.glUniform2ui(GL20.glGetUniformLocation(program, "uPopulationGeneration"), 1, 0);
            GL30.glUniform1ui(GL20.glGetUniformLocation(program, "uStormMotionStamp"), 17);
            GL43.glDispatchCompute(1, 1, 1);
            GL42.glMemoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
            var result = BufferUtils.createByteBuffer(64);
            GL45.glGetNamedBufferSubData(buffers[1], 0, result);
            check(result.getFloat(12) == 1 && Math.abs(result.getFloat(0) - 41) < .02
                    && Math.abs(result.getFloat(16) - 20) < .02, "OpenGL motion changed identity or skipped integration");
            GL45.glNamedBufferSubData(buffers[0], 0, result);
            GL45.glNamedBufferSubData(buffers[2], 0, data[2]);
            GL30.glUniform1ui(GL20.glGetUniformLocation(program, "uStormMotionStamp"), 0);
            GL43.glDispatchCompute(1, 1, 1);
            GL42.glMemoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
            GL45.glGetNamedBufferSubData(buffers[1], 0, result);
            check(result.getFloat(12) == 1 && Math.abs(result.getFloat(0) - 41) > .05, "OpenGL replayed a committed command");
            // Repeat the same committed input. A fresh sideways correction should fade, then expire.
            float baseline = result.getFloat(24), previous = Float.POSITIVE_INFINITY;
            for (float age : new float[]{0f, .5f, .9f}) {
                GL45.glNamedBufferSubData(buffers[8], 0, BufferUtils.createByteBuffer(32)
                        .putFloat(0, 41).putFloat(4, 65).putFloat(8, 3).putFloat(12, -age).putFloat(28, 1));
                GL45.glNamedBufferSubData(buffers[2], 0, data[2]);
                GL43.glDispatchCompute(1, 1, 1);
                GL42.glMemoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
                GL45.glGetNamedBufferSubData(buffers[1], 0, result);
                float change = Math.abs(result.getFloat(24) - baseline);
                check(change < previous && (age < .8f ? change > .001f : change < .0001f),
                        "OpenGL correction decay at " + age + " change=" + change + " previous=" + previous);
                previous = change;
            }
            GL45.glNamedBufferSubData(buffers[8], 0, BufferUtils.createByteBuffer(32));
            GL45.glNamedBufferSubData(buffers[8], partitionOffset, BufferUtils.createByteBuffer(32)
                    .putFloat(0, 41).putFloat(4, 64).putFloat(8, 0).putFloat(16, 42).putFloat(20, 68).putFloat(24, 2));
            GL45.glNamedBufferSubData(buffers[8], traitOffset, BufferUtils.createByteBuffer(32)
                    .putFloat(0, 2).putFloat(4, 1).putFloat(8, 1).putInt(28, 11));
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "uStormPartitions"), 1);
            GL30.glUniform1ui(GL20.glGetUniformLocation(program, "uStormTraitsStamp"), 11);
            GL30.glUniform1ui(GL20.glGetUniformLocation(program, "uStormMotionStamp"), 17);
            command.putFloat(0, 40.6f).putFloat(16, 32);
            GL45.glNamedBufferSubData(buffers[8], motionOffset, command);
            GL45.glNamedBufferSubData(buffers[2], 0, data[2]);
            GL43.glDispatchCompute(1, 1, 1);
            GL42.glMemoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
            GL45.glGetNamedBufferSubData(buffers[1], 0, result);
            check(Math.abs(result.getFloat(0) - 40.65f) < .005 && Math.abs(result.getFloat(16)) < .005
                    && result.getFloat(32) == 2, "OpenGL crossed a partition or ignored member size");
            command.putFloat(0, 41).putFloat(28, 1);
            GL45.glNamedBufferSubData(buffers[8], motionOffset, command);
            GL45.glNamedBufferSubData(buffers[2], 0, data[2]);
            GL43.glDispatchCompute(1, 1, 1);
            GL42.glMemoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
            GL45.glGetNamedBufferSubData(buffers[1], 0, result);
            check(Math.abs(result.getFloat(0) - 42.6f) < .02, "OpenGL trapped a member straddling a new boundary");
            command.putFloat(28, -1);
            GL45.glNamedBufferSubData(buffers[8], motionOffset, command);
            GL45.glNamedBufferSubData(buffers[2], 0, data[2]);
            GL43.glDispatchCompute(1, 1, 1);
            GL42.glMemoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
            GL45.glGetNamedBufferSubData(buffers[2], 0, data[2]);
            check(data[2].getInt(0) == 0, "OpenGL still published a sealed member");
            check(GL11.glGetError() == GL11.GL_NO_ERROR, "OpenGL motion fixture state");
            System.out.println("OpenGL committed motion, scaled partition collision, overlap escape and suspension passed");
        } finally {
            GL20.glUseProgram(0);
            GL15.glDeleteBuffers(buffers);
            GL15.glDeleteBuffers(parameters);
            GL20.glDeleteProgram(program);
        }
    }

    private static void validateInteractionMotion(StormControlNative api, String device) throws Exception {
        try (var staged = new StormStagedDisplay(CAPACITY)) {
            long worker = api.dxr() ? StormDxrNative.create(CAPACITY, device, staged.mappings, 2, 0, 0)
                    : SpatialNative.createStagedStormControl(CAPACITY, device, staged.mappings, 2);
            long deadline = System.nanoTime() + 120_000_000_000L;
            try {
                var journal = new StormControlJournal();
                var state = new StormControlJournal.Parameters(1, true, 1, 19, 0, 64, 0, 8, 0, 0, 0, 1, 1, 6, false);
                journal.append(1, state, List.of(StormControlJournal.Command.lifecycle(true),
                        StormControlJournal.Command.spawn(0, 1, false)), movingTerrainPages());
                submitMovingTick(api, worker, journal, null, deadline, false);
                var command = new StormControlJournal.Command(STORM_CONTROL_INTERACTION_MOTION, 0, 1, 1, 0,
                        new StormControlJournal.Float4(1, 65, 1, 0), new StormControlJournal.Float4(20, 0, 0, 0));
                journal.append(2, state, List.of(command));
                var row = interactionDisplay(api, worker, journal, staged, deadline, 1);
                check(row.getInt(STORM_DISPLAY_KEY_OFFSET) == 0 && Math.abs(row.getFloat(0) - 2) < .01
                        && Math.abs(row.getFloat(4) - 65) < .01 && Math.abs(row.getFloat(32) - 20) < .01,
                        "Committed native display lost moved member position or velocity");
                check((row.getInt(STORM_DISPLAY_KEY_OFFSET + 12) & STORM_DISPLAY_DISCONTINUITY) != 0,
                        "Teleport must break display interpolation");
                var traits = new StormControlJournal.Command(STORM_CONTROL_MEMBER_TRAITS, 0, 1, 0, 0,
                        new StormControlJournal.Float4(2, 1, 1, 0), StormControlJournal.Float4.ZERO);
                var partition = new StormControlJournal.Command(STORM_CONTROL_PARTITION, 0, 1, 0, 0,
                        new StormControlJournal.Float4(2, 64, 0, 0), new StormControlJournal.Float4(3, 68, 2, 0));
                var travel = new StormControlJournal.Command(STORM_CONTROL_INTERACTION_MOTION, 0, 1, 1, 0,
                        new StormControlJournal.Float4(1.6f, 65, 1, 0), new StormControlJournal.Float4(32, 0, 0, 0));
                journal.append(3, state, List.of(traits, travel, partition));
                row = interactionDisplay(api, worker, journal, staged, deadline, 1);
                check(Math.abs(row.getFloat(0) - 1.65f) < .005 && Math.abs(row.getFloat(32)) < .005,
                        "Native member crossed a partition or ignored body scale");
                journal.append(4, state, List.of(new StormControlJournal.Command(STORM_CONTROL_INTERACTION_MOTION, 0, 1, 2, 0,
                        StormControlJournal.Float4.ZERO, StormControlJournal.Float4.ZERO)));
                interactionDisplay(api, worker, journal, staged, deadline, 0);
                journal.append(5, state, List.of(new StormControlJournal.Command(STORM_CONTROL_INTERACTION_MOTION, 0, 1, 5, 0,
                        new StormControlJournal.Float4(5, 65, 1, 0), StormControlJournal.Float4.ZERO)));
                row = interactionDisplay(api, worker, journal, staged, deadline, 1);
                check(row.getInt(STORM_DISPLAY_KEY_OFFSET) == 0 && row.getFloat(0) == 5, "Native restore changed identity or position");
                // The server can send member controls between its 1 Hz population snapshots.
                var earlyOuter = StormControlJournal.Command.outer(1, 1, new StormControlJournal.Float4(50, 65, 1, 0));
                var earlyMotion = new StormControlJournal.Command(STORM_CONTROL_INTERACTION_MOTION, 1, 1, 1, 0,
                        new StormControlJournal.Float4(12, 65, 1, 0), StormControlJournal.Float4.ZERO);
                journal.append(6, state, List.of(earlyOuter, earlyMotion));
                interactionDisplay(api, worker, journal, staged, deadline, 1);
                var grown = new StormControlJournal.Parameters(1, true, 2, 19, 0, 64, 0, 8, 0, 0, 0, 1, 1, 6, false);
                journal.append(7, grown, List.of(StormControlJournal.Command.spawn(1, 1, true)));
                row = interactionDisplay(api, worker, journal, staged, deadline, 2);
                int grownRow = row.getInt(STORM_DISPLAY_KEY_OFFSET) == 1 ? 0 : STORM_DISPLAY_RECORD_BYTES;
                check(row.getInt(grownRow + STORM_DISPLAY_KEY_OFFSET) == 1 && row.getFloat(grownRow) == 12,
                        "Native growth lost the motion received before the population snapshot");
                var increase = new StormControlJournal.Command(STORM_CONTROL_INTERACTION_MOTION, 0, 1, 3, 0,
                        StormControlJournal.Float4.ZERO, new StormControlJournal.Float4(20, 0, 0, 0));
                var decrease = new StormControlJournal.Command(STORM_CONTROL_INTERACTION_MOTION, 0, 1, 3, 0,
                        StormControlJournal.Float4.ZERO, new StormControlJournal.Float4(-10, 0, 0, 0));
                journal.append(8, grown, List.of(command, increase, decrease));
                row = interactionDisplay(api, worker, journal, staged, deadline, 2);
                int sample = row.getInt(STORM_DISPLAY_KEY_OFFSET) == 0 ? 0 : STORM_DISPLAY_RECORD_BYTES;
                check(Math.abs(row.getFloat(sample) - 2.1f) < .01 && Math.abs(row.getFloat(sample + 32) - 22) < .01,
                        "Native relative impulses changed position or lost per-member order");

                var outside = new StormControlJournal.Command(STORM_CONTROL_INTERACTION_MOTION, 0, 1, 1, 0,
                        new StormControlJournal.Float4(7, 65, 1, 0), StormControlJournal.Float4.ZERO);
                var shaft = new StormControlJournal.Command(STORM_CONTROL_SHAFT_RETURN, 0, 1, 0, 0,
                        new StormControlJournal.Float4(1, 69, 1, 4), StormControlJournal.Float4.ZERO);
                var destination = StormControlJournal.Command.outer(0, 2, new StormControlJournal.Float4(35, 69, 1, 0));
                journal.append(9, grown, List.of(outside, destination, shaft));
                row = interactionDisplay(api, worker, journal, staged, deadline, 2);
                sample = row.getInt(STORM_DISPLAY_KEY_OFFSET) == 0 ? 0 : STORM_DISPLAY_RECORD_BYTES;
                check(row.getFloat(sample) > 7 && row.getFloat(sample+32) > 0,
                        "An outside release steered back towards the shaft");
                var inside = new StormControlJournal.Command(STORM_CONTROL_INTERACTION_MOTION, 0, 1, 1, 0,
                        new StormControlJournal.Float4(2, 65, 1, 0), StormControlJournal.Float4.ZERO);
                destination = StormControlJournal.Command.outer(0, 3, new StormControlJournal.Float4(35, 69, 1, 0));
                float climbX = Float.NaN;
                float lastVx = 0, lastVy = 0, lastVz = 0;
                boolean exited = false;
                boolean resumed = false;
                int turnSteps = 0;
                // Allow for the 6 blocks/s flight, including the turn after exit.
                for (int tick = 10; tick < 100; tick++) {
                    journal.append(tick, grown, tick == 10 ? List.of(inside, destination, shaft) : List.of());
                    row = interactionDisplay(api, worker, journal, staged, deadline, 2);
                    sample = row.getInt(STORM_DISPLAY_KEY_OFFSET) == 0 ? 0 : STORM_DISPLAY_RECORD_BYTES;
                    float x = row.getFloat(sample), y = row.getFloat(sample + 4), z = row.getFloat(sample + 8);
                    float vx = row.getFloat(sample + 32), vy = row.getFloat(sample + 36), vz = row.getFloat(sample + 40);
                    if (exited) {
                        if (++turnSteps <= 4) {
                            check(Math.hypot(Math.hypot(vx - lastVx, vy - lastVy), vz - lastVz) <= .91,
                                    "Shaft exit exceeded the gather acceleration budget");
                            double dot = vx * lastVx + vy * lastVy + vz * lastVz;
                            double speeds = Math.hypot(Math.hypot(vx, vy), vz) * Math.hypot(Math.hypot(lastVx, lastVy), lastVz);
                            check(dot + .001 >= Math.cos(Math.PI / 20) * speeds, "Shaft exit turned more than nine degrees in one tick");
                        }
                        if (x > 8) { resumed = true; break; }
                        lastVx = vx; lastVy = vy; lastVz = vz;
                        continue;
                    }
                    check(Math.hypot(Math.hypot(vx, vy), vz) <= 6.01, "Shaft return exceeded the ordinary flight speed");
                    if (y < 65.01f) continue;
                    if (Float.isNaN(climbX)) {
                        climbX = x;
                        check(Math.abs(x-2)<.1f && Math.abs(z - 1) < .1f, "Inside release failed to ascend locally");
                    }
                    check(Math.hypot(x - 1, z - 1) <= 4, "Returning member steered outside the shaft while ascending at tick "
                            + tick + " position " + x + ", " + y + ", " + z + " velocity " + vx + ", " + vy + ", " + vz);
                    if (y >= 69) {
                        check(Math.hypot(x - climbX, z - 1) < .6, "Unexpected cross-shaft flight");
                        check(vy > 2, "Returning member braked to a hover at the shaft mouth");
                        exited = true;
                        lastVx = vx; lastVy = vy; lastVz = vz;
                    }
                }
                check(exited && resumed, "Returning member did not clear the shaft and resume ordinary return flight"
                        + " (exited=" + exited + ", turn steps=" + turnSteps + ", final position="
                        + row.getFloat(sample) + ", " + row.getFloat(sample + 4) + ", " + row.getFloat(sample + 8) + ")");
                // An asymmetric grid at a negative origin. Cycle 4 has a solid column,
                // 5 opens it with one word, 6 reuses resident data without uploading.
                var projected = new StormControlJournal.Command(STORM_CONTROL_SHAFT_RETURN,0,1,0,0,
                        new StormControlJournal.Float4(-1,75,0,8),new StormControlJournal.Float4(0,5,2,1));
                for(int cycle=4;cycle<=7;cycle++){
                    var edit = cycle==4 ? new StormMovingTerrain.Patch(STORM_MOVING_WORDS,
                            new int[]{0,0,0,0,0,0,0,0,8192+70,0},0,10)
                            : new StormMovingTerrain.Patch(STORM_MOVING_WORDS+8,new int[]{8192+64},0,1);
                    var teleport = new StormControlJournal.Command(STORM_CONTROL_INTERACTION_MOTION,0,1,1,0,
                            new StormControlJournal.Float4(cycle==7?3.5f:2.5f,65,1.5f,0),StormControlJournal.Float4.ZERO);
                    destination=StormControlJournal.Command.outer(0,cycle,new StormControlJournal.Float4(35,65,1.5f,0));
                    journal.appendWorldSample(100+cycle,grown,List.of(teleport,destination,projected),null,
                            StormControlJournal.Target.ABSENT,0,List.of(),false,null,List.of(),false,null,false,
                            cycle<6?new StormMovingTerrain.Upload(List.of(edit)):StormMovingTerrain.Upload.EMPTY);
                    row=interactionDisplay(api,worker,journal,staged,deadline,2);
                    sample=row.getInt(STORM_DISPLAY_KEY_OFFSET)==0?0:STORM_DISPLAY_RECORD_BYTES;
                    float vx=row.getFloat(sample+32),vy=row.getFloat(sample+36);
                    check(cycle==5||cycle==6 ? vy>Math.abs(vx) : vx>Math.abs(vy),
                            "Projected shaft cycle "+cycle+" velocity "+vx+", "+vy);
                }
                System.out.println((api.dxr() ? "DXR" : "OptiX") + " projected shaft admission, delta and resident grid passed");
                System.out.println((api.dxr() ? "DXR" : "OptiX") + " shaft return respected ordinary speed and turned smoothly");
                System.out.println((api.dxr() ? "DXR" : "OptiX") + " accepted controls ahead of the population snapshot");
                System.out.println((api.dxr() ? "DXR" : "OptiX") + " committed motion, scaled partition collision and member restoration passed");
            } catch (Throwable failure) {
                failure.printStackTrace();
                throw failure;
            } finally {
                long retirement = System.nanoTime() + 10_000_000_000L;
                while (!api.closeStormControl(worker)) {
                    check(System.nanoTime() < retirement, "Interaction worker retirement");
                    Thread.sleep(1);
                }
            }
        }
    }

    private static void validatePositionRotation(StormControlNative api, String device) throws Exception {
        int population = 610;
        try (var staged = new StormStagedDisplay(population)) {
            long worker = api.dxr() ? StormDxrNative.create(population, device, staged.mappings, 2, 0, 0)
                    : SpatialNative.createStagedStormControl(population, device, staged.mappings, 2);
            long deadline = System.nanoTime() + 60_000_000_000L;
            try {
                var journal = new StormControlJournal();
                var batch = BufferUtils.createByteBuffer(STORM_DOME_BATCH_BYTES);
                var coverage = new java.util.BitSet();
                var id = new StormIdentity(net.minecraft.resources.ResourceLocation.parse("minecraft:overworld"), 1);
                var space = new com.iridium126.createmanaindustry.client.particles.engine.ParticleSpace(29999872,0,-29999872);
                var query = new StormNativeQuery(new StormInteractionPackets.Request(id, 55, 16,
                        List.of(new AABB(-2,63,-2,2,67,2).move(space.x(),0,space.z()),
                                new AABB(18,63,-2,22,67,2).move(space.x(),0,space.z())), List.of(609)), 11, space);
                for (int round = 0; round < 9; round++) {
                    var state = new StormControlJournal.Parameters(1,true,population,19,0,64,0,4,
                            0,0,0,1,1+round*.05f,6,false,0,0,0,query);
                    var commands = new ArrayList<StormControlJournal.Command>();
                    if (round == 0) {
                        commands.add(StormControlJournal.Command.lifecycle(true));
                        commands.add(StormControlJournal.Command.spawn(0,population,true));
                    }
                    for (int i = 0; i < population; i++)
                        commands.add(new StormControlJournal.Command(STORM_CONTROL_INTERACTION_MOTION,i,1,1,0,
                                new StormControlJournal.Float4(i < 600 ? .125f : 20.125f,65,-.375f,0), StormControlJournal.Float4.ZERO));
                    var players = round < 8 ? List.of(new StormControlJournal.Float4(0,65,0,64),
                            new StormControlJournal.Float4(20,65,0,64)) : List.of(new StormControlJournal.Float4(100,65,0,64));
                    journal.appendWorldSample(20+round,state,commands,round==0?movingTerrainPages():null,
                            StormControlJournal.Target.ABSENT,0,players,true,null,List.of(),false);
                    batch.putInt(0,17).putInt(STORM_OUTER_BATCH_OFFSET,99).putInt(STORM_FORMATION_BATCH_OFFSET,123);
                    submitMovingTick(api,worker,journal,batch,deadline,false);
                    var reply = query.decode(batch, 20+round);
                    if (round==0) {
                        var point = reply.records().stream().filter(row -> row.member()==609).findFirst().orElseThrow().position();
                        check(Math.abs(point.x-space.x()-20.125)<.1 && Math.abs(point.z-space.z()+.375)<.1,
                                "Native large-coordinate sub-block precision lost " + point);
                    }
                    check(reply.records().size()==26 && reply.completeRegions()==2 && reply.sequence()==55
                            && reply.motionRevision()==11 && reply.tick()==20+round,"Invalid native interaction batch "+reply);
                    check(reply.records().stream().filter(row -> row.member()==609).count()==1,
                            "Native exact member missing or duplicated");
                    check(batch.getInt(0)==0 && batch.getInt(STORM_OUTER_BATCH_OFFSET)==0,
                            "Stale regional feedback in position-only tick");
                    check(batch.getInt(STORM_FORMATION_BATCH_OFFSET)==123, "Unused geode span copied");
                    int count = batch.getInt(STORM_POSITION_BATCH_OFFSET);
                    check(count==(round<8?256:0),"Position batch size "+count);
                    var frame = new java.util.BitSet();
                    for (int i = 0; i < count; i++) {
                        int row = STORM_POSITION_BATCH_OFFSET+16+i*STORM_POSITION_ROW_BYTES;
                        int member = (int)batch.getFloat(row);
                        check(member>=0 && member<population && !frame.get(member),"Invalid native sample");
                        check(Math.abs(batch.getFloat(row+8)-(member<600?0:20))<1,"Wrong sampled position");
                        frame.set(member);
                    }
                    if (round<8) {
                        check(frame.get(600,610).cardinality()==10,"Small player region starved");
                        for(int i=0;i<population;i++) if(((i*0x9e3779b1)>>>29)==round)
                            check(frame.get(i),"Missing native priority sample "+i);
                    }
                    coverage.or(frame);
                }
                check(coverage.cardinality()==population,"Incomplete native rotation");
                // A stationary cluster is eligible for suppression until the eight-tick refresh.
                for (int step=0;step<5;step++) {
                    int time = new int[]{30,31,38,39,40}[step];
                    var state = new StormControlJournal.Parameters(1,true,population,19,0,64,0,4,
                            0,0,0,1,time*.05f,6,false,0,0,step==3?3:2,query);
                    var commands = new ArrayList<StormControlJournal.Command>();
                    for (int i=600;i<610;i++)
                        commands.add(new StormControlJournal.Command(STORM_CONTROL_INTERACTION_MOTION,i,1,1,0,
                                new StormControlJournal.Float4(20,65,0,0),StormControlJournal.Float4.ZERO));
                    boolean visual = step!=4;
                    journal.appendWorldSample(time,state,commands,null,StormControlJournal.Target.ABSENT,0,
                            visual ? List.of(new StormControlJournal.Float4(20,65,0,64)) : List.of(),
                            visual,null,List.of(),false);
                    submitMovingTick(api,worker,journal,batch,deadline,false);
                    int count = batch.getInt(STORM_POSITION_BATCH_OFFSET);
                    if (visual) check(step==1 ? count<10 : count==10, "Native prediction step "+step+" returned "+count);
                    check(query.decode(batch,time).records().stream().anyMatch(row->row.member()==609),
                            "Prediction suppressed exact feedback");
                }
                System.out.println("Native interaction, prediction, refresh and authority handoff passed");
                System.out.println((api.dxr()?"DXR":"OptiX")+" native rotation passed: 610/610, sparse region, isolated readback");
            } finally {
                while(!api.closeStormControl(worker)){ check(System.nanoTime()<deadline,"Rotation worker retirement"); Thread.sleep(1); }
            }
        }
    }

    private static void validateNativeRitual(StormControlNative api, String device) throws Exception {
        int count = 1024, converted = 512;
        try (var staged = new StormStagedDisplay(count)) {
            long worker = api.dxr() ? StormDxrNative.create(count, device, staged.mappings, 2, 0, 0)
                    : SpatialNative.createStagedStormControl(count, device, staged.mappings, 2);
            long deadline = System.nanoTime() + 60_000_000_000L;
            Throwable failure = null;
            try {
                var journal = new StormControlJournal();
                var state = new StormControlJournal.Parameters(1, true, count, 19,
                        0, 64, 0, 4, 0, 0, 0, 1, 1, 6, false);
                var commands = new ArrayList<StormControlJournal.Command>();
                commands.add(StormControlJournal.Command.lifecycle(true));
                commands.add(StormControlJournal.Command.spawn(0, count, true));
                for (int i = 0; i < converted; i++) {
                    commands.add(new StormControlJournal.Command(STORM_CONTROL_INTERACTION_MOTION, i, 1, 1, 0,
                            new StormControlJournal.Float4(20 + i, 65, 2, 0), StormControlJournal.Float4.ZERO));
                }
                journal.append(1, state, commands, movingTerrainPages());
                var rows = interactionDisplay(api, worker, journal, staged, deadline, count);
                var members = new java.util.BitSet();
                for (int row = 0; row < count; row++) {
                    int offset = row * STORM_DISPLAY_RECORD_BYTES;
                    int member = rows.getInt(offset + STORM_DISPLAY_KEY_OFFSET);
                    check(member >= 0 && member < count && !members.get(member), "Invalid committed ritual identity");
                    members.set(member);
                    float x = rows.getFloat(offset), z = rows.getFloat(offset + 8);
                    if (member < converted) {
                        check(x == 20 + member && z == 2 && rows.getFloat(offset + 4) == 65,
                                "Native ritual missed the imported allay launch origin");
                    } else {
                        check(Math.hypot(x, z) >= 4, "Native ritual member did not start at the growth ring");
                    }
                }
                System.out.println((api.dxr() ? "DXR" : "OptiX") + " committed all 1024 ritual births with explicit origins and growth ring");
            } catch (Throwable cause) {
                failure = cause;
                throw cause;
            } finally {
                while (!api.closeStormControl(worker)) {
                    if (failure != null) break;
                    check(System.nanoTime() < deadline, "Ritual worker retirement");
                    Thread.sleep(1);
                }
            }
        }
    }

    private static ByteBuffer interactionDisplay(StormControlNative api, long worker, StormControlJournal journal,
            StormStagedDisplay staged, long deadline, int expected) throws Exception {
        while (!api.prepareStormDisplaySlot(worker, 0)) {
            check(System.nanoTime() < deadline, "Interaction display slot");
            Thread.sleep(1);
        }
        var tick = journal.sendable();
        var input = BufferUtils.createByteBuffer(tick.bytes());
        check(api.submitStormTick(worker, input, tick.encode(input), 0, false), "Interaction motion submitted");
        journal.sent(tick);
        while (api.pollStormTick(worker, tick.sequence()) == 1) {
            check(System.nanoTime() < deadline, "Interaction tick timeout at " + tick.sequence());
            Thread.sleep(1);
        }
        boolean completed = api.consumeStormTick(worker, tick.sequence()) == 2;
        journal.receive(tick.sequence(), completed);
        if (!completed) {
            String reason = api.stormControlDiagnostics(worker);
            throw new AssertionError("Interaction tick " + tick.sequence() + " failed " + reason);
        }
        long[] meta = new long[2];
        while (api.stagedStormDisplayTime(worker, 0, tick.sequence(), meta) < 0) {
            check(System.nanoTime() < deadline, "Interaction motion display timeout at " + tick.sequence());
            Thread.sleep(1);
        }
        check(meta[0] == expected, "Unexpected living member count " + meta[0]);
        staged.upload(0, expected, meta[1]);
        var row = BufferUtils.createByteBuffer(Math.max(1, expected) * STORM_DISPLAY_RECORD_BYTES);
        if (expected > 0) GL45.glGetNamedBufferSubData(staged.buffer(0), STORM_DISPLAY_HEADER_BYTES, row);
        long fence = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        try {
            while (!api.recycleStormDisplay(worker, 0, tick.sequence(), fence)) {
                check(System.nanoTime() < deadline, "Interaction display retirement");
                Thread.sleep(1);
            }
        } finally { GL32.glDeleteSync(fence); }
        return row;
    }

    private static void validateStagedGameplay(boolean dxr,boolean geodes,boolean moving,String adapter) throws Exception {
        var api=new StormControlNative(dxr);
        var devices=dxr?StormGpuDevices.discoverDxr().stream()
                .filter(gpu->adapter.isEmpty()||gpu.selection().label().equalsIgnoreCase(adapter))
                .map(gpu->gpu.selection().uuid()).toList()
                :List.of(StormGpuDevices.discoverCuda().getFirst().uuid());
        check(!devices.isEmpty(),"Native GPU enumeration");
        for(String device:devices) validateStagedGameplay(api,device,geodes,moving);
        if(moving) for(int probes:new int[]{2,SpatialQueryRuntime.MOTION_PROBES}) benchmarkMovingTerrain(api,devices.getFirst(),probes);
    }

    private static void validateStagedGameplay(StormControlNative api,String device,boolean geodes,boolean moving) throws Exception {
        try(var stage=new StormStagedDisplay(CAPACITY)){
            long worker=api.dxr()?StormDxrNative.create(CAPACITY,device,stage.mappings,SpatialQueryRuntime.MOTION_PROBES,0,0)
                    :SpatialNative.createStagedStormControl(CAPACITY,device,stage.mappings,SpatialQueryRuntime.MOTION_PROBES);
            long deadline=System.nanoTime()+180_000_000_000L;
            try{
                var journal=new StormControlJournal();
                if(geodes)verifyGeodeCrew(api,worker,journal,deadline);
                else if(moving)verifyMovingTerrain(api,worker,journal,deadline);
                else {
                    verifyRingTerrainEdits(api,worker,journal,0,stage,null,deadline);
                    verifyRingReadiness(api,worker,journal,stage,deadline);
                }
                if(api.dxr())System.out.println("DXR_ACTIVE="+StormGpuDevices.shortModel(StormDxrNative.gpuModel(worker)));
            }finally{
                while(!api.closeStormControl(worker)){
                    check(System.nanoTime()<deadline,"Staged ring worker retirement");Thread.sleep(1);
                }
            }
        }
    }

    private static StormControlTerrain movingTerrainPages() {
        return movingTerrainPages(2);
    }
    private static StormControlTerrain movingTerrainPages(int lastX) {
        var pages = new java.util.HashMap<StormCollisionPages.Section,StormCollisionPages.Page>();
        for(int y=2;y<=5;y++)for(int x=-2;x<=lastX;x++)for(int z=-2;z<=2;z++)
            pages.put(new StormCollisionPages.Section(x,y,z), StormCollisionPages.page(1,new int[128]));
        return StormControlTerrain.capture(pages);
    }

    private static StormControlJournal.Float4 gatheredSpearSeat(int rank) {
        int group=HelixTemplate.squad(HelixTemplate.SPEAR,rank);
        double q=HelixTemplate.coordinate(2,rank,0),y=HelixTemplate.coordinate(2,rank,1);
        double z=HelixTemplate.coordinate(2,rank,2)*((group&1)==0?-1:1);
        if(group<=2)return new StormControlJournal.Float4((float)(q+(group==1?2:-32)),(float)(64+y),(float)z,0);
        double angle=(group-3)*Math.PI/3;
        double x=-32+q*Math.cos(.5)+(9.25+y)*Math.sin(.5);
        double r=21.5+y*Math.cos(.5)-q*Math.sin(.5);
        return new StormControlJournal.Float4((float)x,(float)(64+r*Math.cos(angle)-z*Math.sin(angle)),
                (float)(r*Math.sin(angle)+z*Math.cos(angle)),0);
    }

    // Resolve a perpendicular 24 blocks/s crossing at range 54 independently
    // of the server solver, then rotate both endpoints into the frozen basis.
    private static void validateNativeSpear(StormControlNative api,String device) throws Exception {
        int n=4096,id=71;
        double lo=0,hi=2.5;
        for(int i=0;i<40;i++){
            double t=(lo+hi)/2;
            if(Math.hypot(54,24*t)>24+28*(t-.075))lo=t;else hi=t;
        }
        double range=Math.hypot(54,24*hi),c=54/range,s=24*hi/range;
        var start=new Vec3(54*c,64-54*s*.6,-54*s*.8);
        var velocity=new Vec3(24*s,14.4*c,19.2*c);
        double oldPlane=start.x+12,newPlane=range+12;
        try(var staged=new StormStagedDisplay(n)){
            long worker=api.dxr()?StormDxrNative.create(n,device,staged.mappings,2,0,0)
                    :SpatialNative.createStagedStormControl(n,device,staged.mappings,2);
            long deadline=System.nanoTime()+180_000_000_000L;
            boolean success=false;
            try{
                var journal=new StormControlJournal();
                var frame=new HelixGatherFrame(1,0,new Vec3(0,64,0),Vec3.ZERO,Vec3.ZERO,0,0,0,1,Vec3.ZERO,Vec3.ZERO);
                var batch=BufferUtils.createByteBuffer(STORM_DOME_BATCH_BYTES);
                float hitX=0;
                int completed=0;
                for(int tick=1;tick<=42;tick++){
                    var state=new StormControlJournal.Parameters(1,true,n,19,0,64,0,8,0,0,0,1,tick*.05f,6,false);
                    var controls=new ArrayList<StormControlJournal.Command>();
                    if(tick==1){
                        controls.add(StormControlJournal.Command.lifecycle(true));
                        controls.add(StormControlJournal.Command.spawn(0,n,true));
                        for(int i=0;i<n;i++)controls.add(new StormControlJournal.Command(
                                STORM_CONTROL_INTERACTION_MOTION,i,1,1,0,gatheredSpearSeat(i),StormControlJournal.Float4.ZERO));
                    }else if(tick==2){
                        controls.add(StormControlJournal.Command.helixState(id,0,2,true,1,0,.1f,12,0,12,32,(float)newPlane,true));
                        StormControlJournal.Command.helixFrames(controls,id,0,new HelixGatherFrame[]{frame});
                        for(int i=0;i<n;i++)controls.add(StormControlJournal.Command.helixAssign(id,0,i,i,HelixTemplate.SPEAR));
                    }
                    double t=(tick-2)*.05;
                    var from=start.add(velocity.scale(t-.05));
                    var to=start.add(velocity.scale(t));
                    var victim=new StormControlJournal.Target(7,(float)from.x,(float)from.y,(float)from.z,
                            (float)to.x,(float)to.y,(float)to.z);
                    journal.append(tick,state,controls,tick==1?movingTerrainPages(6):null,victim);
                    if(tick==1){
                        submitMovingTick(api,worker,journal,null,deadline,false);
                    }else if(tick!=22&&tick<42){
                        submitMovingTick(api,worker,journal,batch,deadline,false);
                        if(batch.getInt(STORM_DOME_CONTACT_OFFSET)==7){
                            float contact=batch.getFloat(STORM_DOME_CONTACT_OFFSET+16);
                            check(contact<newPlane&&Math.abs(t-hi)<.4,"spurious contact outside crossing");
                            hitX=Math.max(hitX,contact);
                        }
                        for(int word=0;word<n/32;word++){
                            int bits=batch.getInt(STORM_DOME_COMPLETED_OFFSET+4*word);
                            if(bits==0)continue;
                            check(HelixTemplate.squad(2,word*32)==1,"follower retired before reaching the plane");
                            completed+=Integer.bitCount(bits);
                        }
                    }else{
                        var rows=interactionDisplay(api,worker,journal,staged,deadline,n);
                        int checked=0;
                        for(int j=0;j<n;j++){
                            int o=j*STORM_DISPLAY_RECORD_BYTES,i=rows.getInt(o+STORM_DISPLAY_KEY_OFFSET);
                            if(i%256!=0||(tick==22)!=(i%2048==0))continue;
                            double x=rows.getFloat(o),r=Math.hypot(rows.getFloat(o+4)-64,rows.getFloat(o+8));
                            check(Math.abs(x-(tick==22?57.9:21.1))<3,"native spear axial position "+i+" x="+x);
                            check(Math.abs(r-(i%2048<512?0:21.5))<2,"native spear radius "+i+" r="+r);
                            check(Math.abs(rows.getFloat(o+32)-(tick==22?28:12))<2,"native spear speed "+i);
                            checked++;
                        }
                        check(checked==(tick==22?2:14),"missing spear noses");
                    }
                }
                check(hitX>oldPlane,"spear missed a 24 blocks/s crossing past the old plane");
                check(completed>0,"the leader never crossed the new plane");
                success=true;
                System.out.println((api.dxr()?"DXR":"OptiX")+" spear passed, 4096 members, old plane="+oldPlane+
                        ", airborne contact="+hitX+", new plane="+newPlane);
            }finally{
                while(!api.closeStormControl(worker)&&success){check(System.nanoTime()<deadline,"Spear worker retirement");Thread.sleep(1);}
            }
        }
    }

    private static void verifyMovingTerrain(StormControlNative api,long worker,StormControlJournal journal,long deadline) throws Exception {
        var players = List.of(new StormControlJournal.Float4(0,65,0,64),new StormControlJournal.Float4(5,65,0,64));
        var initial = new StormControlJournal.Parameters(1,true,1,19,0,64,0,2,0,0,0,1,1,6,false);
        var batch = BufferUtils.createByteBuffer(STORM_DOME_BATCH_BYTES);
        journal.appendWorldSample(20,initial,List.of(StormControlJournal.Command.lifecycle(true),StormControlJournal.Command.spawn(0,1,false)),
                movingTerrainPages(),StormControlJournal.Target.ABSENT,0,players,true,null,List.of(),false);
        submitMovingTick(api,worker,journal,batch,deadline,false);
        check(batch.getInt(STORM_POSITION_BATCH_OFFSET)==1,"Initial position sample for swept collision");
        float x=batch.getFloat(STORM_POSITION_BATCH_OFFSET+24),z=batch.getFloat(STORM_POSITION_BATCH_OFFSET+32);
        var geometry=StormMovingTerrainFixture.box(-.5f,-2,-1,.5f,2,1,0);
        var pose=StormMovingTerrainFixture.scene(STORM_MOVING_POSE_WORDS,x-4,64,z,x+4,0,1);
        var moving=new StormMovingTerrain.Snapshot(pose,geometry);
        journal.appendWorldSample(21,initial,List.of(),null,StormControlJournal.Target.ABSENT,0,players,true,null,List.of(),false,null,true,
                moving.changesFrom(null));
        submitMovingTick(api,worker,journal,batch,deadline,false);
        check(batch.getInt(STORM_POSITION_BATCH_OFFSET)==1&&batch.getFloat(STORM_POSITION_BATCH_OFFSET+24)>x+4,
                "Fast wall must transfer the swept member out along the contact normal");
        var moved = new StormMovingTerrain.Snapshot(StormMovingTerrainFixture.scene(STORM_MOVING_POSE_WORDS,15,64,z,16,0,2),geometry);
        var update=moved.changesFrom(moving);
        check(update.patches().stream().allMatch(patch->patch.offset()<STORM_MOVING_POSE_WORDS),"Pose-only tick must leave geometry resident");
        journal.appendWorldSample(22,initial,List.of(),null,StormControlJournal.Target.ABSENT,0,players,true,null,List.of(),false,null,true,update);
        submitMovingTick(api,worker,journal,batch,deadline,false);
        journal.appendWorldSample(23,initial,List.of(),null,StormControlJournal.Target.ABSENT,0,players,true,null,List.of(),false);
        submitMovingTick(api,worker,journal,batch,deadline,false);
        check(batch.getInt(STORM_POSITION_BATCH_OFFSET)==1,"Removing moving terrain leaves the member live");
        System.out.println("Moving terrain native sweep, pose-only update and removal passed");
    }

    private static double[] submitMovingTick(StormControlNative api,long worker,StormControlJournal journal,ByteBuffer batch,
                                           long deadline,boolean timed) throws Exception {
        var tick=journal.sendable();
        var input=BufferUtils.createByteBuffer(tick.bytes());
        check(api.submitStormTick(worker,input,tick.encode(input),-1,timed),"Moving terrain tick submission");
        journal.sent(tick);
        while(api.pollStormTick(worker,tick.sequence())==1){
            check(System.nanoTime()<deadline,"Moving terrain worker timeout");Thread.sleep(1);
        }
        check(api.pollStormTick(worker,tick.sequence())==2,api.stormControlDiagnostics(worker));
        if(batch!=null)check(api.copyStormDomeBatch(worker,tick.sequence(),batch),"Moving terrain feedback");
        double[] timing=timed?api.stormTickTiming(worker,tick.sequence()):null;
        check(api.consumeStormTick(worker,tick.sequence())==2,"Moving terrain tick consumption");
        journal.receive(tick.sequence(),true);
        return timing;
    }

    private static void traceProbes(StormControlNative api,String device) throws Exception {
        int n=256,probes=SpatialQueryRuntime.MOTION_PROBES;
        try(var stage=new StormStagedDisplay(n)){
            long worker=api.dxr()?StormDxrNative.create(n,device,stage.mappings,probes,0,0)
                    :SpatialNative.createStagedStormControl(n,device,stage.mappings,probes);
            long deadline=System.nanoTime()+180_000_000_000L;
            try {
                var journal=new StormControlJournal();
                var batch=BufferUtils.createByteBuffer(STORM_DOME_BATCH_BYTES);
                var lines=new ArrayList<String>();
                lines.add("tick,member,x,y,z,vx,vy,vz");
                for(int i=0;i<48;i++){
                    var params=new StormControlJournal.Parameters(1,true,n,19,0,64,0,2,i*.05f,0,0,1,1+i*.05f,6,false,0,0,i+1,null);
                    // Force a complete diagnostic frame even when prediction suppresses ordinary uploads.
                    var commands=new ArrayList<StormControlJournal.Command>();
                    if(i==0){
                        commands.add(StormControlJournal.Command.lifecycle(true));
                        commands.add(StormControlJournal.Command.spawn(0,n,false));
                    }
                    if(i==8||i==28)for(int member=0;member<16;member++)
                        commands.add(StormControlJournal.Command.correction(member,
                                new StormControlJournal.Float4(1,65,0,1+i*.05f),
                                new StormControlJournal.Float4(0,0,0,.85f)));
                    journal.appendWorldSample(20+i,params,commands,i==0?movingTerrainPages():null,
                            StormControlJournal.Target.ABSENT,0,List.of(new StormControlJournal.Float4(0,65,0,64)),true,null,List.of(),false);
                    submitMovingTick(api,worker,journal,batch,deadline,false);
                    int count=batch.getInt(STORM_POSITION_BATCH_OFFSET);
                    check(count==n,"Probe trace population "+count);
                    for(int m=0,row=STORM_POSITION_BATCH_OFFSET+16;m<count;m++,row+=STORM_POSITION_ROW_BYTES){
                        float x=batch.getFloat(row+8),y=batch.getFloat(row+12),z=batch.getFloat(row+16);
                        check(Float.isFinite(x)&&Float.isFinite(y)&&Float.isFinite(z),"Nonfinite motion");
                        lines.add(i+","+(int)batch.getFloat(row)+","+x+","+y+","+z+","+batch.getFloat(row+20)+","+batch.getFloat(row+24)+","+batch.getFloat(row+28));
                    }
                }
                var dir=Path.of(System.getProperty("cmi.benchmark.output","build/benchmarks/current"));
                Files.createDirectories(dir);
                Files.write(dir.resolve(api.dxr()?"dxr-motion.csv":"optix-motion.csv"),lines);
            } finally {
                while(!api.closeStormControl(worker)){check(System.nanoTime()<deadline,"Trace worker retirement");Thread.sleep(1);}
            }
        }
    }

    private static void benchmarkMovingTerrain(StormControlNative api,String device,int probes) throws Exception {
        int population=65536;
        try(var stage=new StormStagedDisplay(population)){
            long worker=api.dxr()?StormDxrNative.create(population,device,stage.mappings,probes,0,0)
                    :SpatialNative.createStagedStormControl(population,device,stage.mappings,probes);
            long deadline=System.nanoTime()+180_000_000_000L;
            var journal=new StormControlJournal();
            var p=new StormControlJournal.Parameters(1,true,population,19,0,64,0,16,0,0,0,1,1,6,false);
            var geometry=StormMovingTerrainFixture.box(-.5f,-2,-2,.5f,2,2,0);
            StormMovingTerrain.Snapshot prior=null;
            try{
                journal.append(1,p,List.of(StormControlJournal.Command.lifecycle(true),StormControlJournal.Command.spawn(0,population,false)),movingTerrainPages());
                submitMovingTick(api,worker,journal,null,deadline,false);
                for(int scenario=0;scenario<3;scenario++){
                    double[] times=new double[32], builds=new double[32], traces=new double[32];
                    int uploadBytes=0;
                    for(int i=0;i<=times.length;i++){
                        float x=scenario==1?128:0;
                        var scene=scenario==0?StormMovingTerrain.EMPTY:new StormMovingTerrain.Snapshot(
                                StormMovingTerrainFixture.pair(STORM_MOVING_POSE_WORDS,x+i*.1f,64,0,.15f,i+1),geometry);
                        var upload=scene.changesFrom(prior);
                        if(i!=0)uploadBytes+=upload.bytes();
                        journal.appendWorldSample(journal.nextLogicalTick(),p,List.of(),null,StormControlJournal.Target.ABSENT,
                                0,List.of(),false,null,List.of(),false,null,scene.active(),upload);
                        var timing=submitMovingTick(api,worker,journal,null,deadline,true);
                        if(i!=0){
                            times[i-1]=java.util.Arrays.stream(timing,0,7).sum();
                            builds[i-1]=timing[2];
                            traces[i-1]=timing[3];
                        }
                        prior=scene;
                    }
                    java.util.Arrays.sort(times);
                    System.out.println("Moving terrain native 65536 probes="+probes+" scenario="+scenario+" p50Ms="+times[times.length/2]+" maxMs="+times[times.length-1]
                            +" buildMeanMs="+java.util.Arrays.stream(builds).average().orElseThrow()
                            +" traceMeanMs="+java.util.Arrays.stream(traces).average().orElseThrow()
                            +" meanMs="+java.util.Arrays.stream(times).average().orElseThrow()
                            +" poseUploadBytes="+uploadBytes);
                }
            }finally{
                while(!api.closeStormControl(worker)){check(System.nanoTime()<deadline,"Moving benchmark worker retirement");Thread.sleep(1);}
            }
        }
    }

    /** Identical synthetic rosters, poses and release events. Timings exclude client encoding. */
    private static void benchmarkShaftRelease(StormControlNative api,String device) throws Exception {
        int count=32768;
        try(var stage=new StormStagedDisplay(count)){
            long worker=api.dxr()?StormDxrNative.create(count,device,stage.mappings,2,0,0):
                    SpatialNative.createStagedStormControl(count,device,stage.mappings,2);
            long deadline=System.nanoTime()+180_000_000_000L;
            var journal=new StormControlJournal();
            var zero=StormControlJournal.Float4.ZERO;
            var p=new StormControlJournal.Parameters(1,true,count,19,0,64,0,16,0,0,0,1,1,6,false);
            var batch=BufferUtils.createByteBuffer(STORM_DOME_BATCH_BYTES);
            var origin=new StormControlJournal.Float4(0,64,0,64);
            int[] heights=new int[128*128];
            java.util.Arrays.fill(heights,8192+50);
            var patch=new StormMovingTerrain.Upload(List.of(new StormMovingTerrain.Patch(STORM_MOVING_WORDS,heights,0,heights.length)));
            try{
                journal.append(1,p,List.of(StormControlJournal.Command.lifecycle(true),
                        StormControlJournal.Command.spawn(0,count,false)),movingTerrainPages());
                submitMovingTick(api,worker,journal,null,deadline,false);
                double[][] elapsed=new double[2][20];
                for(int i=0;i<44;i++){
                    int shape=i%2;
                    long scope=StormControlJournal.Command.formationScope(i+1,0);
                    var commands=new ArrayList<StormControlJournal.Command>(count+4);
                    commands.add(new StormControlJournal.Command(STORM_CONTROL_FORMATION_STATE,0,1,STORM_FORMATION_GATHER,scope,origin,zero));
                    commands.add(new StormControlJournal.Command(STORM_CONTROL_FORMATION_POSE,0,1,0,scope,origin,
                            new StormControlJournal.Float4(0,0,0,1)));
                    commands.add(new StormControlJournal.Command(STORM_CONTROL_FORMATION_MOTION,0,1,0,scope,
                            new StormControlJournal.Float4(0,0,0,1),new StormControlJournal.Float4(0,0,0,shape==0?0:STORM_FORMATION_PROJECTED)));
                    for(int member=0;member<count;member++)
                        commands.add(new StormControlJournal.Command(STORM_CONTROL_FORMATION_SEAT,member,1,80,scope,
                                new StormControlJournal.Float4((member%128-64)*.5f,(member/16384)*2,((member/128)%128-64)*.5f,member),
                                new StormControlJournal.Float4(i+1,0,0,0)));
                    journal.append(journal.nextLogicalTick(),p,commands);
                    submitMovingTick(api,worker,journal,batch,deadline,false);
                    int attached=0;
                    for(int word=0;word<count/32;word++)attached+=Integer.bitCount(batch.getInt(STORM_FORMATION_SEATED_OFFSET+word*4));
                    check(attached==count,"Missing initial occupations: "+attached);
                    commands.clear();
                    commands.add(new StormControlJournal.Command(STORM_CONTROL_FORMATION_STATE,0,1,0,scope,zero,zero));
                    commands.add(new StormControlJournal.Command(STORM_CONTROL_SHAFT_RETURN,0,1,0,0,
                            shape==0?new StormControlJournal.Float4(0,100,0,64):new StormControlJournal.Float4(-64,100,-64,91),
                            shape==0?new StormControlJournal.Float4(50,0,0,0):new StormControlJournal.Float4(0,128,128,1)));
                    journal.appendWorldSample(journal.nextLogicalTick(),p,commands,null,StormControlJournal.Target.ABSENT,
                            0,List.of(),false,null,List.of(),false,null,false,i==1?patch:StormMovingTerrain.Upload.EMPTY);
                    double ms=java.util.Arrays.stream(submitMovingTick(api,worker,journal,null,deadline,true),0,7).sum();
                    if(i>=4)elapsed[shape][(i-4)/2]=ms;
                }
                for(int shape=0;shape<2;shape++){
                    var samples=elapsed[shape];
                    java.util.Arrays.sort(samples);
                    System.out.printf(java.util.Locale.ROOT,"%s %s release=%d p50Ms=%.3f p95Ms=%.3f%n",
                            api.dxr()?"DXR":"OptiX",shape==0?"circular":"projected",count,samples[9],samples[18]);
                }
            } finally {
                while(!api.closeStormControl(worker)){
                    check(System.nanoTime()<deadline,"Shaft benchmark worker retirement");
                    Thread.sleep(1);
                }
            }
        }
    }

    private static void benchmarkGeodePursuit(StormControlNative api,String device) throws Exception {
        int population=4096,sites=4;
        // Spawn clear of the capture volume so even first-tick docking cannot
        // reduce the measured full-population peak. Keep all four moving sites.
        int stormX=22;
        int[] geometry=StormMovingTerrainFixture.box(-1,-2,-2,1,2,2,0);
        for(int limit:new int[]{population,64})try(var stage=new StormStagedDisplay(population)){
            long worker=api.dxr()?StormDxrNative.create(population,device,stage.mappings,2,0,0):
                    SpatialNative.createStagedStormControl(population,device,stage.mappings,2);
            long deadline=System.nanoTime()+180_000_000_000L;
            var journal=new StormControlJournal();
            var batch=BufferUtils.createByteBuffer(STORM_DOME_BATCH_BYTES);
            int peak=0,firstHalf=-1,first90=-1,last=0;
            long pursuitSteps=0;
            try{
                var initial=new StormControlJournal.Parameters(1,true,population,19,stormX,64,0,16,0,0,0,1,1,6,false);
                journal.append(1,initial,List.of(StormControlJournal.Command.lifecycle(true),
                        StormControlJournal.Command.spawn(0,population,false)),movingTerrainPages());
                submitMovingTick(api,worker,journal,null,deadline,false);
                StormMovingTerrain.Snapshot prior=null;
                double[] times=new double[100];
                // Time the same 100 steps, then watch stragglers until the server timeout.
                int completion=-1;
                for(int i=0;i<600;i++){
                    float sway=(float)Math.sin(i*.15)*.7f;
                    var commands=new ArrayList<StormControlJournal.Command>();
                    var zero=StormControlJournal.Float4.ZERO;
                    for(int site=0;site<sites;site++){
                        long scope=StormControlJournal.Command.formationScope(site+1,site);
                        float x=(site%2)*4+sway,z=(site/2)*4;
                        var center=new StormControlJournal.Float4(x,64,z,3);
                        commands.add(new StormControlJournal.Command(STORM_CONTROL_FORMATION_STATE,0,1,STORM_FORMATION_CARRY,scope,center,zero));
                        commands.add(new StormControlJournal.Command(STORM_CONTROL_FORMATION_POSE,0,1,0,scope,center,
                                new StormControlJournal.Float4(0,0,0,1)));
                        commands.add(new StormControlJournal.Command(STORM_CONTROL_FORMATION_MOTION,0,1,0,scope,
                                new StormControlJournal.Float4((float)Math.cos(i*.15)*2.1f,0,0,1),zero));
                    }
                    if(i==0)for(int member=0;member<limit;member++){
                        int site=member%sites;
                        long scope=StormControlJournal.Command.formationScope(site+1,site);
                        commands.add(new StormControlJournal.Command(STORM_CONTROL_FORMATION_SEAT,member,1,32,scope,
                                new StormControlJournal.Float4(-2.5f,1+member%3*.4f,0,member/sites),
                                new StormControlJournal.Float4(1,0,0,0)));
                    }
                    var scene=new StormMovingTerrain.Snapshot(
                            StormMovingTerrainFixture.pair(STORM_MOVING_POSE_WORDS,sway,64,0,.07f,i+1),geometry);
                    var p=new StormControlJournal.Parameters(1,true,population,19,stormX,64,0,16,0,0,0,1,1+i*.05f,6,false);
                    journal.appendWorldSample(journal.nextLogicalTick(),p,commands,null,StormControlJournal.Target.ABSENT,
                            0,List.of(),false,null,List.of(),false,null,true,scene.changesFrom(prior));
                    double ms=java.util.Arrays.stream(submitMovingTick(api,worker,journal,batch,deadline,true),0,7).sum();
                    int seated=0;
                    for(int word=0;word<population/32;word++)
                        seated+=Integer.bitCount(batch.getInt(STORM_FORMATION_SEATED_OFFSET+word*4));
                    check(seated<=limit,"An unassigned storm member reported a seat");
                    peak=Math.max(peak,limit-seated);
                    pursuitSteps+=limit-seated;
                    if(firstHalf<0&&seated*2>=limit)firstHalf=i+1;
                    if(first90<0&&seated*10>=limit*9)first90=i+1;
                    last=seated;
                    if(i>=12&&i<times.length+12)times[i-12]=ms;
                    if(seated==limit&&completion<0)completion=i+1;
                    if(i>=times.length+11&&seated==limit)break;
                    prior=scene;
                }
                java.util.Arrays.sort(times);
                check(peak==limit,"Pressure test did not exercise the assigned pursuit population");
                check(last==limit,"Pursuit timed out with "+(limit-last)+" undocked members");
                System.out.printf(java.util.Locale.ROOT,"%s geode candidates=%d sites=%d pursuitPeak=%d halfTick=%d readyTick=%d seated=%d completeTick=%d pursuitSteps=%d meanMs=%.3f p95Ms=%.3f p99Ms=%.3f%n",
                        api.dxr()?"DXR":"OptiX",population,sites,peak,firstHalf,first90,last,completion,pursuitSteps,java.util.Arrays.stream(times).average().orElseThrow(),times[94],times[98]);
            }finally{
                while(!api.closeStormControl(worker)){
                    check(System.nanoTime()<deadline,"Geode benchmark worker retirement");Thread.sleep(1);
                }
            }
        }
    }

    private static void verifyGeodeCrew(StormControlNative api,long worker,StormControlJournal journal,
                                        long deadline) throws Exception {
        final int crewCount=4;
        boolean serviced=false,followed=false;
        var pages=new java.util.HashMap<StormCollisionPages.Section,StormCollisionPages.Page>();
        for(int x=-1;x<=1;x++)for(int y=2;y<=6;y++)for(int z=-1;z<=1;z++){
            var solid=new int[StormCollisionPages.WORDS];
            for(int sy=0;sy<16;sy++)for(int sz=0;sz<16;sz++)for(int sx=0;sx<16;sx++){
                int wx=16*x+sx,wz=16*z+sz;
                boolean floor=y==2&&sy<13;
                boolean wall=(y==3||y==4)&&(Math.abs(wx+.5)>4||Math.abs(wz+.5)>4);
                if(!floor&&!wall)continue;
                int cell=(sy*16+sz)*16+sx;
                solid[cell>>>5]|=1<<(cell&31);
            }
            pages.put(new StormCollisionPages.Section(x,y,z),StormCollisionPages.page(1,solid));
        }
        int stormX=16,stormY=82;
        int slot=STORM_FORMATION_SLOTS-1,id=91;
        int base=STORM_FORMATION_BATCH_OFFSET+slot*8;
        long scope=StormControlJournal.Command.formationScope(id,slot);
        var zero=StormControlJournal.Float4.ZERO;
        var top=new StormControlJournal.Float4(2,1.3f,0,0);
        var underside=new StormControlJournal.Float4(2,-3,0,1);
        float half=(float)Math.sqrt(.5);
        var rotation=new StormControlJournal.Float4(0,half,0,half);
        var batch=BufferUtils.createByteBuffer(STORM_DOME_BATCH_BYTES);
        int lift=-1, carry=-1, docked=-1, released=-1;
        boolean passedMouth=false, passedKnot=false;
        var shell=StormMovingTerrainFixture.box(1,-2.5f,-.8f,3,.5f,.8f,0);
        StormMovingTerrain.Snapshot previousShell=null;
        float oldX=1,oldY=46,oldZ=0;
        var positions=new Vec3[crewCount];
        for(int i=0;i<900;i++){
            var commands=new ArrayList<StormControlJournal.Command>();
            float y=lift<0?46:Math.min(85,46+Math.max(0,i-lift)*.4f);
            if(y==85&&carry<0)carry=i;
            float x=carry<0?1:1+Math.min(7,(i-carry)*.2f), z=carry<0?0:-2;
            if(docked>=0)x+=Math.min(2,(i-docked)*.2f);
            int phase=released>=0?0:carry>=0?STORM_FORMATION_CARRY:lift>=0?STORM_FORMATION_LIFT:STORM_FORMATION_GATHER;
            int revision=phase==STORM_FORMATION_GATHER?1:phase==STORM_FORMATION_LIFT?2:3;
            if(i==0){
                commands.add(StormControlJournal.Command.lifecycle(true));
                commands.add(StormControlJournal.Command.spawn(0,crewCount,false));
            }else{
                commands.add(new StormControlJournal.Command(STORM_CONTROL_FORMATION_STATE,0,1,phase,scope,
                        new StormControlJournal.Float4(x,y,z,5),new StormControlJournal.Float4(0,81,0,4)));
                if(phase!=0){
                    commands.add(new StormControlJournal.Command(STORM_CONTROL_FORMATION_POSE,0,1,0,scope,
                            new StormControlJournal.Float4(x,y,z,81),rotation));
                    commands.add(new StormControlJournal.Command(STORM_CONTROL_FORMATION_MOTION,0,1,0,scope,
                            new StormControlJournal.Float4((x-oldX)*20,(y-oldY)*20,(z-oldZ)*20,revision),zero));
                }
                if(i==1){
                    commands.add(new StormControlJournal.Command(STORM_CONTROL_FORMATION_SEAT,0,1,0,scope,top,
                            new StormControlJournal.Float4(1,1,0,0)));
                    float knot=Float.intBitsToFloat((1020<<10)|(1022<<20));
                    commands.add(new StormControlJournal.Command(STORM_CONTROL_FORMATION_SEAT,0,1,128,scope,
                            new StormControlJournal.Float4(knot,0,0,0),zero));
                }
                if(i==lift)commands.add(new StormControlJournal.Command(STORM_CONTROL_FORMATION_SEAT,0,1,16,scope,top,
                        new StormControlJournal.Float4(1,0,0,0)));
                if(i==carry)commands.add(new StormControlJournal.Command(STORM_CONTROL_FORMATION_SEAT,1,1,32,scope,underside,
                        new StormControlJournal.Float4(2,0,0,0)));
            }
            if(i==carry){
                // A solid port and a remote OCCUPIED lane with no local attachment yet.
                commands.add(new StormControlJournal.Command(STORM_CONTROL_FORMATION_SEAT,2,1,0,scope,
                        new StormControlJournal.Float4(2,-1,0,2),new StormControlJournal.Float4(3,0,0,0)));
                commands.add(new StormControlJournal.Command(STORM_CONTROL_FORMATION_SEAT,3,1,16,scope,
                        new StormControlJournal.Float4(2,2,0,3),new StormControlJournal.Float4(4,0,0,0)));
            }
            var scene=StormMovingTerrain.EMPTY;
            if(carry>=0){
                int[] poses=StormMovingTerrainFixture.scene(STORM_MOVING_POSE_WORDS,oldX,y,oldZ,x,0,i);
                poses[13]=Float.floatToIntBits(oldY);
                poses[18]=Float.floatToIntBits(z);
                poses[25]=poses[21]=Float.floatToIntBits(half);
                poses[27]=poses[23]=Float.floatToIntBits(half);
                scene=new StormMovingTerrain.Snapshot(poses,shell);
            }
            var players=List.of(new StormControlJournal.Float4(0,82,0,81),new StormControlJournal.Float4(.5f,77.2f,-1.5f,77),
                    new StormControlJournal.Float4(x,y+2,z,y),new StormControlJournal.Float4(x,y-3.3f,z-2,y-4),
                    new StormControlJournal.Float4(stormX,stormY,0,stormY));
            journal.appendWorldSample(20+i,new StormControlJournal.Parameters(1,true,crewCount,19,stormX,stormY,0,2,
                    0,0,0,1,1+i*.05f,6,false),commands,i==0?StormControlTerrain.capture(pages):null,
                    StormControlJournal.Target.ABSENT,0,players,true,null,List.of(),false,null,scene.active(),scene.changesFrom(previousShell));
            if(scene.active())previousShell=scene;
            oldX=x;oldY=y;oldZ=z;
            var tick=journal.sendable();
            var input=BufferUtils.createByteBuffer(tick.bytes());
            check(api.submitStormTick(worker,input,tick.encode(input),-1,false),"Geode tick submission");
            journal.sent(tick);
            while(api.pollStormTick(worker,tick.sequence())==1){
                check(System.nanoTime()<deadline,"Geode worker timeout");Thread.sleep(1);
            }
            check(api.pollStormTick(worker,tick.sequence())==2,api.stormControlDiagnostics(worker));
            check(api.copyStormDomeBatch(worker,tick.sequence(),batch),"Geode gameplay receipt");
            check(api.consumeStormTick(worker,tick.sequence())==2,"Geode control receipt");
            journal.receive(tick.sequence(),true);
            java.util.Arrays.fill(positions,null);
            int count=batch.getInt(STORM_POSITION_BATCH_OFFSET);
            for(int n=0,row=STORM_POSITION_BATCH_OFFSET+16;n<count;n++,row+=STORM_POSITION_ROW_BYTES){
                int member=(int)batch.getFloat(row);
                positions[member]=new Vec3(stormX+batch.getFloat(row+8),stormY+batch.getFloat(row+12),batch.getFloat(row+16));
            }
            int seated=batch.getInt(STORM_FORMATION_SEATED_OFFSET);
            if(phase==STORM_FORMATION_GATHER&&i>0){
                check(batch.getInt(base)==id&&batch.getInt(base+4)==revision,"Gather receipt revision");
                check((seated&2)==0,"Unassigned member seated during GATHER");
                if(positions[0]!=null){
                    passedMouth|=positions[0].distanceTo(new Vec3(1,81,-2))<.55;
                    passedKnot|=positions[0].distanceTo(new Vec3(.5,77.2,-1.5))<.55;
                }
                if((seated&1)!=0){
                    check(passedMouth&&passedKnot,"Static route skipped a waypoint");
                    lift=i+1;
                }
            }else if(phase==STORM_FORMATION_LIFT&&positions[0]!=null){
                check(positions[0].distanceTo(new Vec3(x,y+1,z-2))<.08,"Stationary seat was lost during LIFT");
            }else if(phase==STORM_FORMATION_CARRY){
                if(positions[0]!=null)check(positions[0].distanceTo(new Vec3(x,y+1,z-2))<.08,"Top seat was lost during CARRY");
                if((seated&4)!=0&&positions[2]!=null){
                    double gap=positions[2].distanceTo(new Vec3(x,y-1.3,z-2));
                    check(gap<=8.01&&gap>.5,"Container receipt outside reach or snapped inside machine: "+gap);
                    serviced=true;
                }
                check((seated&8)==0,"Remote OCCUPIED sent a new readiness receipt");
                if(positions[3]!=null&&positions[3].distanceTo(new Vec3(x,y+1.7,z-2))<.08)followed=true;
                if((seated&2)!=0&&docked<0)docked=i;
                if(docked>=0&&positions[1]!=null){
                    check(positions[1].distanceTo(new Vec3(x,y-3.3,z-2))<.08,"Bottom seat did not follow the rigid body");
                    if(i-docked>=12&&serviced&&followed)released=i;
                }
            }else if(released>=0&&i-released>8&&positions[0]!=null
                    &&positions[0].distanceTo(new Vec3(x,y+1,z-2))>.3){
                System.out.println("Geode slot 64: mouth, static detour, pre-lift seating, CARRY pursuit, solid port, remote occupancy and release passed");
                return;
            }
        }
        throw new AssertionError("Geode crew did not complete: mouth="+passedMouth+", knot="+passedKnot+", lift="+lift+
                ", carry="+carry+", dock="+docked+", release="+released+", positions="+java.util.Arrays.toString(positions));
    }

    private static void validateOpenGlStatus() {
        var before = ClientConfig.stormSimulation;
        var runtime = SpatialQueryRuntime.INSTANCE;
        try {
            ClientConfig.stormSimulation = new ClientConfig.StormSimulation(StormSimulationBackend.OPENGL,
                    StormSimulationGpu.FOLLOW_MINECRAFT);
            runtime.beforeStormActivation(com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE);
            var status = runtime.hardwareStatus();
            check(status.phase() == SpatialQueryRuntime.HardwarePhase.RUNNING && status.api().equals("opengl"),
                    "OpenGL route");
            check(status.transport().equals("opengl-local") && status.simulationGpu().equals(status.renderer()),
                    "OpenGL uses the rendering GPU");
            check(!status.diagnostics().contains("gl_queries") && !status.diagnostics().contains("GL Storm submissions"),
                    "OpenGL hardware diagnostics have no cumulative counters");
        } finally {
            ClientConfig.stormSimulation = before;
            runtime.close();
        }
    }

    private static void validateOptixQueryTiming() throws Exception {
        int packetBytes = SPATIAL_HEADER_BYTES + SPATIAL_RECORD_BYTES;
        long bridge = SpatialNative.createBuffers(packetBytes, RT_SLOTS);
        long worker = SpatialNative.create(bridge, 1, 0, 2, 1, "");
        long deadline = System.nanoTime() + 10_000_000_000L;
        for (int sequence = 1; sequence <= 3; sequence++) {
            boolean timed = sequence == 2;
            var input = BufferUtils.createByteBuffer(packetBytes).order(ByteOrder.LITTLE_ENDIAN);
            input.putInt(0, 0x41313149).putInt(4, ABI).putLong(8, sequence).putLong(16, 1)
                    .putLong(24, sequence).putLong(32, sequence + 1).putInt(40, 1)
                    .putFloat(48, 1).putFloat(52, .05f).putFloat(56, .1f).putLong(64, 1)
                    .putInt(72, 1).putInt(76, 2).putInt(116, 48);
            input.putFloat(SPATIAL_HEADER_BYTES + 12, .34f).putFloat(SPATIAL_HEADER_BYTES + 16, 8)
                    .putFloat(SPATIAL_HEADER_BYTES + 28, 16).putInt(SPATIAL_HEADER_BYTES + 36, 1234)
                    .putInt(SPATIAL_HEADER_BYTES + 40, 9).putInt(SPATIAL_HEADER_BYTES + 44, 1)
                    .putFloat(SPATIAL_HEADER_BYTES + 48, 8);
            GL45.glNamedBufferSubData(SpatialNative.buffers(bridge, 0)[0], 0, input);
            check(timed ? SpatialNative.submitRange(worker, 0, sequence, sequence, 1, 0, 1, 0)
                    : SpatialNative.submitRangeUntimed(worker, 0, sequence, sequence, 1, 0, 1, 0),
                    "OptiX query submission");
            while (SpatialNative.poll(worker, 0, sequence) == 1) {
                check(System.nanoTime() < deadline, "OptiX query timeout");
                Thread.sleep(1);
            }
            check(SpatialNative.poll(worker, 0, sequence) == 2, SpatialNative.diagnostics(worker));
            int receipt = SpatialNative.consume(worker, 0, sequence);
            long fence = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
            try {
                check(receipt == 0, "OptiX query receipt " + receipt);
                if (timed) {
                    check(java.util.Arrays.stream(SpatialNative.timing(worker, 0, sequence)).sum() > 0,
                            "OptiX query timing enabled");
                } else {
                    try {
                        SpatialNative.timing(worker, 0, sequence);
                        throw new AssertionError("Untimed OptiX query exposed timings");
                    } catch (IllegalStateException expected) {
                        check(expected.getMessage().contains("timing was not requested"), "OptiX query timing disabled");
                    }
                }
            } finally {
                while (!SpatialNative.recycle(worker, 0, sequence, fence)) {
                    check(System.nanoTime() < deadline, "OptiX query retirement");
                    Thread.sleep(1);
                }
                GL32.glDeleteSync(fence);
            }
        }
        while (!SpatialNative.close(worker)) {
            check(System.nanoTime() < deadline, "OptiX worker retirement");
            Thread.sleep(1);
        }
        SpatialNative.closeBuffers(bridge);
    }

    private static void validateDxr() throws Exception {
        var devices = StormGpuDevices.discoverDxr();
        var render = StormGpuDevices.renderAdapter();
        check(render.luid() != 0, "OpenGL renderer LUID required");
        check(!devices.isEmpty(), "DXR device enumeration");
        check(StormGpuDevices.discoverDxr().equals(devices), "Stable PnP selection across device enumeration");
        var catalog = StormGpuDevices.discover();
        check(catalog.stream().map(StormGpuDevices.Device::luid).distinct().count() == catalog.size(), "One choice per physical GPU");
        var renderer = catalog.stream().filter(device -> device.luid() == render.luid()).findFirst().orElseThrow();
        var auto = new ClientConfig.StormSimulation(StormSimulationBackend.AUTO, StormSimulationGpu.FOLLOW_MINECRAFT);
        var autoRoute = StormGpuDevices.resolve(auto);
        check(autoRoute.shared() && autoRoute.dxr() == renderer.cudaUuid().isEmpty(), "AUTO follows this GPU and prefers OptiX");
        check(autoRoute.equals(StormGpuDevices.resolve(new ClientConfig.StormSimulation(
                StormSimulationBackend.AUTO, renderer.selection()))), "Pinning the rendering GPU uses the same route");
        var api = new StormControlNative(true);
        try (var staged = new StormStagedDisplay(CAPACITY)) {
            var missing = StormDxrNative.create(CAPACITY, "PNP-" + "0".repeat(64), staged.mappings, 2, render.luid(), render.nodes());
            var journal = new StormControlJournal();
            journal.append(1, new StormControlJournal.Parameters(2, true, MEMBERS, 19, 0, 64, 0, 8,
                    0, 0, 0, 1, .05f, 6, false), List.of(StormControlJournal.Command.spawn(0, MEMBERS, false)));
            var tick = journal.sendable();
            var input = BufferUtils.createByteBuffer(tick.bytes());
            int bytes = tick.encode(input);
            check(api.submitStormTick(missing, input, bytes, -1, false), "Missing DXR input submission");
            long deadline = System.nanoTime() + 10_000_000_000L;
            while (api.pollStormTick(missing, 1) == 1) {
                check(System.nanoTime() < deadline, "Missing DXR device detection");
                Thread.sleep(1);
            }
            check(api.consumeStormTick(missing, 1) == 4, "Missing DXR device failed");
            check(api.stormControlDiagnostics(missing).contains("unavailable"), "Missing DXR device diagnostics");
            while (!api.closeStormControl(missing)) Thread.sleep(1);
        }
        for (var device : devices) {
            var selection = device.selection();
            check(selection.equals(StormSimulationGpu.parse(selection.value())), "DXR device serialization");
            boolean same = device.luid() == render.luid();
            System.out.println("DXR_DEVICE=" + selection.label() + " PCI=" + device.pci() +
                    " transport=" + (same ? "d3d12-shared" : "cross-adapter-staged"));
            try (var staged = same ? null : new StormStagedDisplay(CAPACITY);
                 var shared = same ? new StormDxrSharedDisplay() : null) {
                if (same) {
                    StormDxrSharedDisplay.requireInterop(render);
                    try {
                        StormDxrSharedDisplay.requireInterop(new StormGpuDevices.RenderAdapter(render.luid(), 2));
                        throw new AssertionError("Unsupported node mask accepted for DXR sharing");
                    } catch (IllegalStateException expected) {
                        check(expected.getMessage().contains("node 0"), "Same-adapter interoperability diagnostics");
                    }
                }
                var route = StormGpuDevices.resolve(new ClientConfig.StormSimulation(StormSimulationBackend.DXR, selection));
                check(route.dxr() && route.shared() == same && route.id().equals(selection.uuid()), "Explicit DXR route");
                long worker = StormDxrNative.create(CAPACITY, route.id(), same ? null : staged.mappings,
                        2, render.luid(), render.nodes());
                check(exercise(api, worker, 0, staged, shared, selection.label()).size() == RT_SLOTS, "DXR display snapshots");
            }
        }
        check(GL11.glGetError() == GL11.GL_NO_ERROR, "OpenGL DXR display lifecycle");
        System.out.println("Storm DXR display transfer passed");
    }

    private static void verifyDxrBirthAtCapacity(String adapter) throws Exception {
        int capacity=OpenGlStormScene.CAPACITY, population=65536;
        var render=StormGpuDevices.renderAdapter();
        var devices=StormGpuDevices.discoverDxr().stream()
                .filter(gpu->adapter.isEmpty()||gpu.selection().label().equalsIgnoreCase(adapter)).toList();
        check(!devices.isEmpty(),"DXR device enumeration");
        var api=new StormControlNative(true);
        for(var device:devices){
            System.out.println("DXR full-capacity birth on "+device.selection().label());
            try(var staged=new StormStagedDisplay(capacity)){
                long worker=StormDxrNative.create(capacity,device.selection().uuid(),staged.mappings,2,0,0);
                long deadline=System.nanoTime()+90_000_000_000L;
                Throwable failure=null;
                try{
                    var journal=new StormControlJournal();
                    var pages=new java.util.HashMap<StormCollisionPages.Section,StormCollisionPages.Page>();
                    for(int x=-7;x<=7;x++)for(int z=-7;z<=7;z++) {
                        pages.put(new StormCollisionPages.Section(x,3,z),new StormCollisionPages.Page(1,StormCollisionPages.SOLID,null));
                        for(int y=4;y<=7;y++)pages.put(new StormCollisionPages.Section(x,y,z),
                                new StormCollisionPages.Page(1,StormCollisionPages.AIR,null));
                    }
                    for(int i=0;i<3;i++){
                        var commands=i==0?List.of(StormControlJournal.Command.lifecycle(true),
                                StormControlJournal.Command.spawn(0,population,false)):List.<StormControlJournal.Command>of();
                        journal.appendWorldSample(30+i,new StormControlJournal.Parameters(2,true,population,19,0,72,0,90,
                                0,0,0,1,.05f*i,13,false),commands,i==0?StormControlTerrain.capture(pages):null,
                                StormControlJournal.Target.ABSENT,0,List.of(new StormControlJournal.Float4(0,73,0,72)),
                                i==0,null,List.of(),true);
                        var tick=journal.sendable();
                        var input=BufferUtils.createByteBuffer(tick.bytes());
                        check(api.submitStormTick(worker,input,tick.encode(input),i,false),"DXR birth submission");
                        journal.sent(tick);
                        while(api.pollStormTick(worker,tick.sequence())==1){
                            if(System.nanoTime()>=deadline)
                                throw new AssertionError("DXR birth tick "+tick.sequence()+" timed out: "+api.stormControlDiagnostics(worker));
                            Thread.sleep(1);
                        }
                        check(api.consumeStormTick(worker,tick.sequence())==2,api.stormControlDiagnostics(worker));
                        journal.receive(tick.sequence(),true);
                        long[] meta=new long[2];
                        while(api.stagedStormDisplayTime(worker,i,tick.sequence(),meta)<0){
                            check(System.nanoTime()<deadline,"DXR birth staged readback timeout");Thread.sleep(1);
                        }
                        check(meta[0]==population,"DXR birth did not publish all members");
                        staged.upload(i,(int)meta[0],meta[1]);
                        var displayed=BufferUtils.createByteBuffer(STORM_DISPLAY_HEADER_BYTES);
                        GL45.glGetNamedBufferSubData(staged.buffer(i),0,displayed);
                        check(displayed.getInt(8)==population&&displayed.getInt(STORM_DISPLAY_READY_OFFSET)==1,
                                "DXR birth was not uploaded to the OpenGL display");
                        long fence=GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE,0);
                        try{
                            while(!api.recycleStormDisplay(worker,i,tick.sequence(),fence)){
                                check(System.nanoTime()<deadline,"DXR birth display retirement");Thread.sleep(1);
                            }
                        }finally{GL32.glDeleteSync(fence);}
                    }
                    System.out.println("DXR first three snapshots passed with "+population+" members; same adapter="+(device.luid()==render.luid()));
                }catch(Exception|AssertionError error){
                    failure=error;
                    throw error;
                }finally{
                    long retireDeadline=System.nanoTime()+10_000_000_000L;
                    try {
                        while(!api.closeStormControl(worker)){
                            check(System.nanoTime()<retireDeadline,"DXR birth worker retirement");Thread.sleep(1);
                        }
                    } catch (Exception|AssertionError error) {
                        if(failure==null)throw error;
                        failure.addSuppressed(error);
                    }
                }
            }
        }
    }

    private static List<ByteBuffer> exercise(StormControlNative api, long worker, long bridge, StormStagedDisplay staged,
                                             StormDxrSharedDisplay shared, String dxrModel) throws Exception {
        long deadline = System.nanoTime() + 120_000_000_000L;
        var journal = new StormControlJournal();
        var packet = new ClientboundStormColumnPacket(null, 1, 79, false, 13,
                .01f, .12f, 12, 15, 17, 0, 62, 0, 68, 0, 0, 8, new int[] {0});
        var birth = List.of(StormControlJournal.Command.lifecycle(true), StormControlJournal.Command.spawn(0, MEMBERS, false));
        var column = List.of(StormControlJournal.Command.columnState(HIGH_COLUMN, packet, true),
                StormControlJournal.Command.columnAssign(packet.id(), HIGH_COLUMN, 0, 0));
        var death = List.of(StormControlJournal.Command.damage(1, 999, 0, 0, true));
        var frames = new java.util.ArrayList<ByteBuffer>(RT_SLOTS);
        var receipts = BufferUtils.createByteBuffer(STORM_DOME_BATCH_BYTES);
        for (int i = 0; i < 4; i++) {
            journal.append(i + 1, new StormControlJournal.Parameters(2, true, MEMBERS, 19, 0, 64, 0, 8,
                    0, 0, 0, 1, (i + 1) * .05f, 6, false), switch (i) {
                        case 0 -> birth;
                        case 1 -> column;
                        case 2 -> death;
                        default -> List.of();
                    });
            var tick = journal.sendable();
            int slot = i < RT_SLOTS ? i : -1;
            if (slot >= 0) {
                while (!api.prepareStormDisplaySlot(worker, slot)) {
                    check(System.nanoTime() < deadline, "Display slot unavailable");
                    Thread.sleep(1);
                }
            }
            var input = BufferUtils.createByteBuffer(tick.bytes());
            int size = tick.encode(input);
            boolean timed = i == 1 || i == 2;
            check(api.submitStormTick(worker, input, size, slot, timed), "Tick submission");
            journal.sent(tick);
            while (api.pollStormTick(worker, tick.sequence()) == 1) {
                check(System.nanoTime() < deadline, "Gameplay receipt timeout at sequence " + tick.sequence());
                Thread.sleep(1);
            }
            if (i == 2 && api.pollStormTick(worker, tick.sequence()) == 2) {
                check(api.copyStormDomeBatch(worker, tick.sequence(), receipts), "Starfall gameplay receipt");
                check(receipts.getInt(STORM_COLUMN_BATCH_OFFSET + HIGH_COLUMN * STORM_COLUMN_BATCH_STRIDE)
                        == packet.id(), "Starfall gameplay identity");
            }
            check(api.pollStormTick(worker, tick.sequence()) == 2, api.stormControlDiagnostics(worker));
            if (timed) {
                var timings = api.stormTickTiming(worker, tick.sequence());
                check(java.util.Arrays.stream(timings, 0, 7).sum() > 0, "Opt-in stage timing");
            } else {
                try {
                    api.stormTickTiming(worker, tick.sequence());
                    throw new AssertionError("Untimed tick exposed stage timings");
                } catch (IllegalStateException expected) {
                    check(expected.getMessage().contains("timing was not requested"), "Timing disabled");
                }
            }
            int status = api.consumeStormTick(worker, tick.sequence());
            check(status == 2, "Gameplay receipt: " + api.stormControlDiagnostics(worker));
            journal.receive(tick.sequence(), true);
        }
        check(journal.committed() == 4, "Gameplay advanced with all display slots held");
        if (api.dxr()) {
            String model = StormGpuDevices.shortModel(StormDxrNative.gpuModel(worker));
            check(model.equals(dxrModel), "The selected DXR adapter actually ran the simulation");
            System.out.println("DXR_ACTIVE=" + model);
        }
        long[] metadata = new long[2];
        for (int slot = 0; slot < RT_SLOTS; slot++) {
            int buffer;
            if (staged != null) {
                while (api.stagedStormDisplayTime(worker, slot, slot + 1L, metadata) < 0) {
                    check(System.nanoTime() < deadline, "Staged copy timeout");
                    Thread.sleep(1);
                }
                check(metadata[0] == MEMBERS, "Compacted member count");
                long expected = slot == 0 ? 0 : 1L << HIGH_COLUMN;
                check(metadata[1] == expected, "Sparse column mask at slot " + slot);
                int copied = staged.upload(slot, (int) metadata[0], metadata[1]);
                check(copied == STORM_DISPLAY_HEADER_BYTES + MEMBERS * STORM_DISPLAY_RECORD_BYTES
                        + (expected == 0 ? 0 : COLUMN_BYTES), "Valid byte ranges only");
                buffer = staged.buffer(slot);
            } else if (shared != null) {
                try {
                    api.stagedStormDisplayTime(worker, slot, slot + 1L, metadata);
                    throw new AssertionError("DXR shared snapshot exposed a CPU transfer");
                } catch (IllegalStateException expected) {
                    check(expected.getMessage().contains("display request"), "DXR shared slots have no staged readback");
                }
                buffer = shared.acquire(worker, slot, slot + 1L);
            } else {
                buffer = SpatialNative.buffers(bridge, slot)[1];
            }
            var records = BufferUtils.createByteBuffer(MEMBERS * STORM_DISPLAY_RECORD_BYTES);
            GL45.glGetNamedBufferSubData(buffer, STORM_DISPLAY_HEADER_BYTES, records);
            check(records.getInt(STORM_DISPLAY_KEY_OFFSET) == 0, "First member identity");
            check(records.getInt(STORM_DISPLAY_RECORD_BYTES + STORM_DISPLAY_KEY_OFFSET) == 1, "Second member identity");
            if (slot == 0) check((records.getInt(STORM_DISPLAY_KEY_OFFSET + 12) & STORM_DISPLAY_BIRTH) != 0, "Birth flag");
            if (slot > 0) check(records.getInt(STORM_DISPLAY_KEY_OFFSET + 4) == packet.id(), "Column assignment");
            if (slot == 2) {
                var curve = BufferUtils.createByteBuffer(STORM_DISPLAY_COLUMN_BYTES);
                GL45.glGetNamedBufferSubData(buffer, COLUMN_BASE + HIGH_COLUMN * COLUMN_BYTES, curve);
                check(curve.getInt(32) == packet.id(), "Starfall descent curve publication");
                check(curve.getFloat(STORM_DISPLAY_COLUMN_ARC_OFFSET + 64 * Float.BYTES) > 0, "Starfall arc table");
                check(records.getFloat(STORM_DISPLAY_RECORD_BYTES + STORM_DISPLAY_APPEARANCE_OFFSET) <= 0,
                        "Member death reached display");
            }
            frames.add(records);
            long fence = shared == null ? GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0) : 0;
            try {
                while (!(shared == null ? api.recycleStormDisplay(worker, slot, slot + 1L, fence)
                        : shared.recycle(worker, slot, slot + 1L))) {
                    check(System.nanoTime() < deadline, "Display lease retirement");
                    Thread.sleep(1);
                }
            } finally {
                if (fence != 0) GL32.glDeleteSync(fence);
            }
        }
        verifyHelixGatherReceipt(api, worker, journal, deadline);
        if (shared != null) {
            journal.append(6, new StormControlJournal.Parameters(3, true, MEMBERS, 19, 0, 64, 0, 8,
                    0, 0, 0, 1, .30f, 6, false), birth);
            var tick = journal.sendable();
            var input = BufferUtils.createByteBuffer(tick.bytes());
            check(api.prepareStormDisplaySlot(worker, 0), "Shared slot returned after OpenGL release");
            check(api.submitStormTick(worker, input, tick.encode(input), 0, false), "New identity reused shared slot");
            journal.sent(tick);
            while (api.pollStormTick(worker, tick.sequence()) == 1) {
                check(System.nanoTime() < deadline, "Reused slot receipt timeout");
                Thread.sleep(1);
            }
            check(api.consumeStormTick(worker, tick.sequence()) == 2, "New identity receipt");
            journal.receive(tick.sequence(), true);
            var header = BufferUtils.createByteBuffer(STORM_DISPLAY_HEADER_BYTES);
            int sharedBuffer = shared.acquire(worker, 0, tick.sequence());
            // Inspect GPU-visible bytes because a direct CPU read of the imported buffer can return stale data.
            int copiedHeader = GL45.glCreateBuffers();
            try {
                GL45.glNamedBufferStorage(copiedHeader, STORM_DISPLAY_HEADER_BYTES, 0);
                GL45.glCopyNamedBufferSubData(sharedBuffer, copiedHeader, 0, 0, STORM_DISPLAY_HEADER_BYTES);
                GL45.glGetNamedBufferSubData(copiedHeader, 0, header);
            } finally {
                GL45.glDeleteBuffers(copiedHeader);
            }
            long sequence = header.getLong(16), identity = header.getLong(32);
            check(sequence == tick.sequence() && identity == tick.parameters().identity(),
                    "Reused snapshot header has sequence " + sequence + " and identity " + identity
                            + "; expected " + tick.sequence() + " and " + tick.parameters().identity());
            while (!shared.recycle(worker, 0, tick.sequence())) {
                check(System.nanoTime() < deadline, "Reused slot fence retirement");
                Thread.sleep(1);
            }
        }
        verifyRingTerrainEdits(api,worker,journal,bridge,staged,shared,deadline);
        while (!api.closeStormControl(worker)) {
            check(System.nanoTime() < deadline, "Native session retirement");
            Thread.sleep(1);
        }
        if (bridge != 0) SpatialNative.closeBuffers(bridge);
        return List.copyOf(frames);
    }

    private static void verifyRingTerrainEdits(StormControlNative api,long worker,StormControlJournal journal,
                                               long bridge,StormStagedDisplay staged,StormDxrSharedDisplay shared,
                                               long deadline) throws Exception {
        var pages=new java.util.HashMap<StormCollisionPages.Section,StormCollisionPages.Page>();
        var masks=new java.util.HashMap<StormCollisionPages.Section,int[]>();
        int[] clear=new int[128];java.util.Arrays.fill(clear,-1);
        for(int x=-1;x<=0;x++)for(int y=3;y<=4;y++)for(int z=-1;z<=0;z++){
            var section=new StormCollisionPages.Section(x,y,z);
            pages.put(section,new StormCollisionPages.Page(1,StormCollisionPages.SOLID,null));
            masks.put(section,clear);
        }
        int ringId=123,ringSlot=STORM_RING_SLOTS-1;
        long scope=(long)ringSlot<<32|ringId;
        var zero=new StormControlJournal.Float4(0,0,0,0);
        var ring=List.of(
                new StormControlJournal.Command(STORM_CONTROL_RING_STATE,0,1,1,scope,
                        new StormControlJournal.Float4(0,64,0,1),new StormControlJournal.Float4(0,0,1,1)),
                new StormControlJournal.Command(STORM_CONTROL_RING_BASIS,0,1,0,scope,
                        new StormControlJournal.Float4(1,0,0,0),zero),
                new StormControlJournal.Command(STORM_CONTROL_RING_ASSIGN,0,1,0,scope,zero,zero),
                new StormControlJournal.Command(STORM_CONTROL_RING_ASSIGN,1,1,1,scope,zero,zero));
        for(int i=0;i<4;i++){
            var commands=i==0?List.of(StormControlJournal.Command.lifecycle(true),
                    StormControlJournal.Command.spawn(0,MEMBERS,false)):i==1?ring:List.<StormControlJournal.Command>of();
            var edits=i==2?StormTerrainEdits.pack(1,masks):i==3?StormTerrainEdits.pack(2,java.util.Map.of()):null;
            journal.appendWorldSample(20+i,new StormControlJournal.Parameters(4,true,MEMBERS,19,0,64,0,2,
                    0,0,0,1,1+i*.05f,6,false),commands,i==0?StormControlTerrain.capture(pages):null,
                    StormControlJournal.Target.ABSENT,0,List.of(),false,null,List.of(),false,edits);
            var tick=journal.sendable();int slot=i==0?-1:0;
            if(slot>=0)check(api.prepareStormDisplaySlot(worker,slot),"Ring display slot");
            var input=BufferUtils.createByteBuffer(tick.bytes());
            check(api.submitStormTick(worker,input,tick.encode(input),slot,false),"Ring edit tick submission");
            journal.sent(tick);
            while(api.pollStormTick(worker,tick.sequence())==1){
                check(System.nanoTime()<deadline,"Ring edit worker timeout");Thread.sleep(1);
            }
            check(api.consumeStormTick(worker,tick.sequence())==2,api.stormControlDiagnostics(worker));
            journal.receive(tick.sequence(),true);
            if(slot<0)continue;
            int buffer;
            if(staged!=null){
                var meta=new long[2];
                while(api.stagedStormDisplayTime(worker,slot,tick.sequence(),meta)<0){
                    check(System.nanoTime()<deadline,"Ring staged copy timeout");Thread.sleep(1);
                }
                staged.upload(slot,(int)meta[0],meta[1]);buffer=staged.buffer(slot);
            }else if(shared!=null)buffer=shared.acquire(worker,slot,tick.sequence());
            else buffer=SpatialNative.buffers(bridge,slot)[1];
            int copy=GL45.glCreateBuffers();
            var records=BufferUtils.createByteBuffer(MEMBERS*STORM_DISPLAY_RECORD_BYTES);
            try {
                GL45.glNamedBufferStorage(copy,records.capacity(),0);
                GL45.glCopyNamedBufferSubData(buffer,copy,STORM_DISPLAY_HEADER_BYTES,0,records.capacity());
                GL45.glGetNamedBufferSubData(copy,0,records);
            }finally{GL45.glDeleteBuffers(copy);}
            for(int member=0;member<MEMBERS;member++){
                int key=member*STORM_DISPLAY_RECORD_BYTES+STORM_DISPLAY_KEY_OFFSET;
                check(records.getInt(key+4)==ringId,"Ring assignment uses the independent highest ring slot");
                boolean embedded=(records.getInt(key+12)&4)!=0;
                check(embedded==(i!=2),"Sparse clear/replacement must affect native occupancy with no terrain upload. Step "+i);
            }
            long fence=shared==null?GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE,0):0;
            try{
                while(!(shared==null?api.recycleStormDisplay(worker,slot,tick.sequence(),fence)
                        :shared.recycle(worker,slot,tick.sequence()))){
                    check(System.nanoTime()<deadline,"Ring display retirement");Thread.sleep(1);
                }
            }finally{if(fence!=0)GL32.glDeleteSync(fence);}
        }
        System.out.println("Ring assignment and paused terrain-upload edit/restore passed");
    }

    private static void verifyRingReadiness(StormControlNative api, long worker, StormControlJournal journal,
                                            StormStagedDisplay staged, long deadline) throws Exception {
        var clear = new int[128];
        java.util.Arrays.fill(clear, -1);
        var edits = new java.util.HashMap<StormCollisionPages.Section, int[]>();
        for (int x = -1; x <= 0; x++) for (int y = 3; y <= 4; y++) for (int z = -1; z <= 0; z++)
            edits.put(new StormCollisionPages.Section(x,y,z), clear);
        int ringId = 124, ringSlot = STORM_RING_SLOTS - 1, holding = 3;
        long scope = (long) ringSlot << 32 | ringId;
        var zero = StormControlJournal.Float4.ZERO;
        var setup = new ArrayList<StormControlJournal.Command>();
        setup.add(StormControlJournal.Command.lifecycle(true));
        setup.add(StormControlJournal.Command.spawn(0, CAPACITY, false));
        setup.add(new StormControlJournal.Command(STORM_CONTROL_RING_STATE, 0, 1, 2, scope,
                new StormControlJournal.Float4(0,64,0,2), new StormControlJournal.Float4(0,0,1,2)));
        setup.add(new StormControlJournal.Command(STORM_CONTROL_RING_BASIS, 0, 1, 0, scope,
                new StormControlJournal.Float4(1,0,0,0), zero));
        for (int rank=0; rank<CAPACITY; rank++)
            setup.add(new StormControlJournal.Command(STORM_CONTROL_RING_ASSIGN,0+rank,1,rank,scope,zero,zero));
        var hold = new StormControlJournal.Command(STORM_CONTROL_RING_STATE, 0, 1, holding, scope,
                new StormControlJournal.Float4(0,64,0,2), new StormControlJournal.Float4(0,0,1,2));
        String source = Files.readString(Path.of("src/main/resources/assets/createmanaindustry/shaders/particles/chunks/storm_ring.glsl"));
        int shader = GL20.glCreateShader(GL43.GL_COMPUTE_SHADER);
        GL20.glShaderSource(shader,"#version 450 core\n#define CMI_RING_REPORT\n" + source + """
                layout(local_size_x=16) in;
                layout(std430,binding=0) readonly buffer Snapshot { uvec4 rows[]; } snapshot;
                void main() {
                    uint row = 4u+5u*gl_GlobalInvocationID.x;
                    uvec4 key = snapshot.rows[row+4u];
                    if (uintBitsToFloat(snapshot.rows[row+3u].x)<=0. || (key.w&7u)!=0u) return;
                    vec3 target,reference,axis;
                    uint phase;
                    uint assignment=cmiRingSample(key.x,target,reference,axis,phase);
                    cmiRingReport(assignment,phase,uintBitsToFloat(snapshot.rows[row]).xyz,
                        uintBitsToFloat(snapshot.rows[row+2u]).xyz,target,reference);
                }
                """);
        GL20.glCompileShader(shader);
        check(GL20.glGetShaderi(shader,GL20.GL_COMPILE_STATUS)!=0,GL20.glGetShaderInfoLog(shader));
        int program = GL20.glCreateProgram();
        GL20.glAttachShader(program,shader);
        GL20.glLinkProgram(program);
        GL20.glDeleteShader(shader);
        check(GL20.glGetProgrami(program,GL20.GL_LINK_STATUS)!=0,GL20.glGetProgramInfoLog(program));
        int report=GL45.glCreateBuffers(), texture=GL45.glCreateTextures(GL31.GL_TEXTURE_BUFFER);
        int frame=131072*4+ringSlot*64, ready=131072*4+STORM_RING_SLOTS*64+ringSlot*4;
        var contents=BufferUtils.createByteBuffer(ready+4);
        for(int rank=0;rank<CAPACITY;rank++)contents.putInt(rank*4,(rank<<8)|(ringSlot+1));
        contents.putFloat(frame+4,64).putFloat(frame+12,2).putFloat(frame+24,1).putFloat(frame+28,2)
                .putFloat(frame+32,1).putFloat(frame+44,2);
        GL45.glNamedBufferData(report,contents,GL15.GL_DYNAMIC_COPY);
        GL45.glTextureBuffer(texture,GL30.GL_R32UI,report);
        GL20.glUseProgram(program);
        GL20.glUniform1i(GL20.glGetUniformLocation(program,"uStormRingEnabled"),1);
        GL20.glUniform1i(GL20.glGetUniformLocation(program,"uStormRingReport"),1);
        GL42.glBindImageTexture(7,texture,0,false,0,GL15.GL_READ_WRITE,GL30.GL_R32UI);
        var written=BufferUtils.createIntBuffer(1);
        var phaseWord=BufferUtils.createFloatBuffer(1).put(0,holding);
        int streak=0, best=0;
        try {
            for(int i=0;i<115;i++){
                float seconds=(40+i)/20f;
                var commands=i==0?setup:i==36?List.of(hold):List.<StormControlJournal.Command>of();
                journal.appendWorldSample(40+i,new StormControlJournal.Parameters(5,true,CAPACITY,19,0,64,0,2,
                        0,0,0,1,seconds,6,false),commands,null,
                        StormControlJournal.Target.ABSENT,0,List.of(),false,null,List.of(),false,
                        i==0?StormTerrainEdits.pack(3,edits):null);
                var tick=journal.sendable();
                var input=BufferUtils.createByteBuffer(tick.bytes());
                int slot=i<35?-1:0;
                check(api.submitStormTick(worker,input,tick.encode(input),slot,false),"Ring readiness submission");
                journal.sent(tick);
                while(api.pollStormTick(worker,tick.sequence())==1){
                    check(System.nanoTime()<deadline,"Ring readiness GPU timeout");Thread.sleep(1);
                }
                check(api.consumeStormTick(worker,tick.sequence())==2,api.stormControlDiagnostics(worker));
                journal.receive(tick.sequence(),true);
                if(slot<0)continue;
                var meta=new long[2];
                while(api.stagedStormDisplayTime(worker,slot,tick.sequence(),meta)<0){
                    check(System.nanoTime()<deadline,"Ring readiness transfer timeout");Thread.sleep(1);
                }
                check(meta[0]==CAPACITY,"Incomplete ring snapshot");
                staged.upload(slot,(int)meta[0],meta[1]);
                if(i==36)GL45.glNamedBufferSubData(report,frame+44,phaseWord);
                GL45.glNamedBufferSubData(report,ready,written.put(0,0));
                GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER,0,staged.buffer(slot));
                GL20.glUniform1f(GL20.glGetUniformLocation(program,"uStormRingSeconds"),seconds);
                GL43.glDispatchCompute(1,1,1);
                GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT|GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
                GL45.glGetNamedBufferSubData(report,ready,written);
                int count=Integer.bitCount(written.get(0));
                long fence=GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE,0);
                try {
                    while(!api.recycleStormDisplay(worker,slot,tick.sequence(),fence)){
                        check(System.nanoTime()<deadline,"Ring readiness display retirement");Thread.sleep(1);
                    }
                }finally{GL32.glDeleteSync(fence);}
                if(i==35)check(count==0,"Approaching crew produced firing readiness");
                if(i>=36){
                    best=Math.max(best,count);
                    streak=count>=15?streak+1:0;
                    if(streak==3)break;
                }
            }
            check(streak==3,"Three holding samples at slot 192 never reached 15 ready members (best "+best+")");
            System.out.println("Ring slot 192 produced three firing-ready samples from native member poses");
        } finally {
            GL20.glUseProgram(0);
            GL20.glDeleteProgram(program);
            GL11.glDeleteTextures(texture);
            GL15.glDeleteBuffers(report);
        }
    }

    private static void verifyHelixGatherReceipt(StormControlNative api, long worker, StormControlJournal journal,
                                                 long deadline) throws InterruptedException {
        int id = 71, slot = STORM_DOME_SLOTS - 1;
        var frame = HelixGatherFrame.initial(new Vec3(0, 64, 0), new Vec3(1, 0, 0), Vec3.ZERO);
        var controls = new ArrayList<StormControlJournal.Command>();
        controls.add(StormControlJournal.Command.helixState(id, slot, 1, true, 1, .25f, 1, 2, 0, 12, 32, 64, true));
        StormControlJournal.Command.helixFrames(controls, id, slot, new HelixGatherFrame[]{frame});
        controls.add(StormControlJournal.Command.helixAssign(id, slot, 0, 0));
        journal.append(5, new StormControlJournal.Parameters(2, true, MEMBERS, 19, 0, 64, 0, 8,
                0, 0, 0, 1, .25f, 6, false), controls);
        var tick = journal.sendable();
        var input = BufferUtils.createByteBuffer(tick.bytes());
        check(api.submitStormTick(worker, input, tick.encode(input), -1, false), "Helix gather submission");
        journal.sent(tick);
        while (api.pollStormTick(worker, tick.sequence()) == 1) {
            check(System.nanoTime() < deadline, "Helix gather receipt timeout");
            Thread.sleep(1);
        }
        check(api.pollStormTick(worker, tick.sequence()) == 2, api.stormControlDiagnostics(worker));
        var batch = BufferUtils.createByteBuffer(STORM_DOME_BATCH_BYTES);
        check(api.copyStormDomeBatch(worker, tick.sequence(), batch), "Helix gather receipt");
        check(api.consumeStormTick(worker, tick.sequence()) == 2, "Helix gather receipt consumed");
        journal.receive(tick.sequence(), true);

        int reference = STORM_HELIX_REFERENCE_OFFSET + slot * STORM_HELIX_REFERENCE_BYTES;
        check(batch.getInt(slot * Integer.BYTES) == id && batch.getInt(reference) == frame.version()
                && batch.getInt(reference + 4) == 1, "Helix gather reference is valid");
        int pauses = STORM_DOME_PAUSED_OFFSET + slot * STORM_DOME_FLOWS * Float.BYTES;
        var pauseTimes = new float[STORM_DOME_FLOWS];
        for (int flow = 0; flow < pauseTimes.length; flow++) {
            float pause = batch.getFloat(pauses + flow * Float.BYTES);
            pauseTimes[flow] = Float.isFinite(pause) ? pause : -1;
        }
        var flowState = new DomeGatherState(pauseTimes);
        check(flowState.revision() == 0, "Helix gather receipt included Dome pauses: " + flowState.revision());
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
