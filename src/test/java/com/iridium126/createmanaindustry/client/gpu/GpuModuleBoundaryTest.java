package com.iridium126.createmanaindustry.client.gpu;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Bytecode boundary rules. Each rule scans every reference a class can emit
 * (fields, method descriptors, instructions, handles, constants, nested
 * classes), not only direct method calls, so a rule cannot be bypassed by
 * storing a handle or reading a static field.
 */
class GpuModuleBoundaryTest {
    private static final String ROOT = "com/iridium126/createmanaindustry/client/";
    private static final String SOURCES = "src/main/java";

    private static final String[] BUSINESS = {
            ROOT + "particles/", ROOT + "greattrick/", ROOT + "hex/", ROOT + "packages/", ROOT + "allaystorm/"};

    private static final String ENGINE = ROOT + "particles/engine/";
    private static final String[] ENGINE_INTERNALS = {
            ENGINE + "ParticleRuntime", ENGINE + "CMIParticleEngine", ENGINE + "ParticleBuffers",
            ENGINE + "ParticlePrograms", ENGINE + "ParticleFrameLatch"};
    // AllayStormRuntime sizes its player scratch arrays from MAX_STORM_PLAYERS and builds
    // damage flags, but never touches a buffer, program or the runtime itself.
    private static final String[] WITHOUT_BUFFERS = {
            ENGINE + "ParticleRuntime", ENGINE + "CMIParticleEngine",
            ENGINE + "ParticlePrograms", ENGINE + "ParticleFrameLatch", "org/lwjgl/opengl/"};

    private ClassNode read(String type) throws IOException {
        return readType(ROOT + type);
    }

    private ClassNode readType(String internalName) throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(internalName + ".class")) {
            assertNotNull(in, internalName);
            var node = new ClassNode();
            new ClassReader(in).accept(node, 0);
            return node;
        }
    }

    /** Reads a type and every nested class defined inside it. */
    private List<ClassNode> readWithNested(String type) throws IOException {
        var seen = new LinkedHashSet<String>();
        var nodes = new ArrayList<ClassNode>();
        collect(ROOT + type, seen, nodes);
        return nodes;
    }

    private void collect(String internalName, Set<String> seen, List<ClassNode> nodes) throws IOException {
        if (!seen.add(internalName)) return;
        var node = readType(internalName);
        nodes.add(node);
        for (var inner : node.innerClasses)
            if (inner.name.startsWith(internalName + "$")) collect(inner.name, seen, nodes);
    }

    private void excludes(String type, String... forbidden) throws IOException {
        for (String name : forbidden) requireType(name);
        for (var node : readWithNested(type))
            for (String reference : references(node))
                for (String name : forbidden)
                    assertFalse(reference.contains(name),
                            node.name + " references " + name + " through " + reference);
    }

    /** A renamed or deleted forbidden class must break the rule instead of silently disabling it. */
    private static void requireType(String name) {
        if (name.endsWith("/")) return; // package prefix
        try (InputStream in = GpuModuleBoundaryTest.class.getClassLoader().getResourceAsStream(name + ".class")) {
            assertNotNull(in, "stale boundary entry; class no longer exists: " + name);
        } catch (IOException e) {
            fail(e);
        }
    }

    private static List<String> references(ClassNode node) {
        var out = new ArrayList<String>();
        add(out, node.superName);
        for (String implemented : node.interfaces) add(out, implemented);
        for (var field : node.fields) {
            add(out, field.desc);
            add(out, field.signature);
        }
        for (var method : node.methods) {
            add(out, method.desc);
            add(out, method.signature);
            for (String exception : method.exceptions) add(out, exception);
            for (var instruction : method.instructions) {
                if (instruction instanceof MethodInsnNode call) {
                    add(out, call.owner);
                    add(out, call.desc);
                } else if (instruction instanceof FieldInsnNode field) {
                    add(out, field.owner);
                    add(out, field.desc);
                } else if (instruction instanceof TypeInsnNode type) {
                    add(out, type.desc);
                } else if (instruction instanceof MultiANewArrayInsnNode array) {
                    add(out, array.desc);
                } else if (instruction instanceof LdcInsnNode constant) {
                    addConstant(out, constant.cst);
                } else if (instruction instanceof InvokeDynamicInsnNode dynamic) {
                    add(out, dynamic.desc);
                    addHandle(out, dynamic.bsm);
                    for (Object argument : dynamic.bsmArgs) addConstant(out, argument);
                }
            }
        }
        return out;
    }

    private static void addConstant(List<String> out, Object value) {
        if (value instanceof Type type) {
            add(out, type.getDescriptor());
        } else if (value instanceof Handle handle) {
            addHandle(out, handle);
        } else if (value instanceof ConstantDynamic dynamic) {
            add(out, dynamic.getDescriptor());
            addHandle(out, dynamic.getBootstrapMethod());
            for (int i = 0; i < dynamic.getBootstrapMethodArgumentCount(); i++)
                addConstant(out, dynamic.getBootstrapMethodArgument(i));
        }
    }

    private static void addHandle(List<String> out, Handle handle) {
        if (handle == null) return;
        add(out, handle.getOwner());
        add(out, handle.getDesc());
    }

    private static void add(List<String> out, String value) {
        if (value != null) out.add(value);
    }

    /** Every type in a package directory, so a new shared mechanism is covered automatically. */
    private static List<String> packageTypes(String pkg) throws IOException {
        try (var files = Files.walk(Path.of(SOURCES, ROOT + pkg))) {
            return files.filter(path -> path.toString().endsWith(".java"))
                    .map(path -> Path.of(SOURCES).relativize(path).toString().replace('\\', '/'))
                    .map(name -> name.substring(0, name.length() - ".java".length()))
                    .map(name -> name.substring(ROOT.length()))
                    .toList();
        }
    }

    @Test void sharedMechanismsHaveNoBusinessDependency()throws IOException{
        for (String type : packageTypes("gpu")) excludes(type, BUSINESS);
    }

    @Test void businessProducersUseNarrowPortsAndHexDoesNotRequireTheGeneralPool()throws IOException{
        excludes("allaystorm/StarfallGpuBuffers", ENGINE_INTERNALS);
        excludes("allaystorm/AllayStormRuntime", WITHOUT_BUFFERS);
        excludes("allaystorm/StormParticlePort", ENGINE_INTERNALS);
        excludes("allaystorm/StormEmitterPort", ENGINE_INTERNALS);
        excludes("allaystorm/StormFeedbackPort", ENGINE_INTERNALS);
        excludes("allaystorm/StormInteractionPort", ENGINE_INTERNALS);
        excludes("allaystorm/StormWaveContactTarget", ENGINE_INTERNALS);
        excludes("allaystorm/StormFeedback", ENGINE_INTERNALS);
        excludes("greattrick/sharedfate/SharedFateGpu", ENGINE_INTERNALS);
        excludes("greattrick/partition/PartitionGpu",
                ENGINE + "ParticleRuntime", ENGINE + "CMIParticleEngine", ENGINE + "ParticleBuffers",
                ENGINE + "ParticlePrograms", ENGINE + "ParticleFrameLatch",
                "com/iridium126/createmanaindustry/client/greattrick/sharedfate/SharedFateGpu");
        excludes("hex/pattern/HexPatternService", ENGINE_INTERNALS);
    }
}
