package com.iridium126.createmanaindustry.bootstrap;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class TricksterJarPatchServiceTest {
    private static final String MIXIN = "dev/enjarai/trickster/mixin/client/key/KeyBindingMixin.class";
    private static final String WORLD_MIXIN = "dev/enjarai/trickster/mixin/chunk_pinning/ServerWorldMixin.class";

    @TempDir Path mods;
    private Path trickster;
    private Path feyflower;
    private Path owo;
    private String originalOwo;

    @BeforeEach
    void installReleasedArtifacts() throws IOException {
        trickster = install("trickster");
        feyflower = install("feyflower");
        owo = install("owo");
        originalOwo = sha(owo);
    }

    @Test
    void firstAndSecondLaunchKeepOfficialOwoAndOriginalBackups() throws IOException {
        String rawTrickster = sha(trickster);
        String rawFeyflower = sha(feyflower);
        byte[] chunkInjection = read(trickster, WORLD_MIXIN);
        assertTrue(TricksterJarPatchService.patchMods(mods));
        assertEquals(rawTrickster, sha(backup(trickster)));
        assertEquals(rawFeyflower, sha(backup(feyflower)));
        assertArrayEquals(chunkInjection, read(trickster, WORLD_MIXIN));
        assertPatched(trickster);
        assertPatched(feyflower);
        String patchedTrickster = sha(trickster);
        String patchedFeyflower = sha(feyflower);
        assertTrue(TricksterJarPatchService.patchMods(mods));
        assertEquals(patchedTrickster, sha(trickster));
        assertEquals(patchedFeyflower, sha(feyflower));
        assertEquals(originalOwo, sha(owo));
    }

    @Test
    void interruptedWithOnlyTricksterPatched() throws IOException {
        resumeAfterRestoring(feyflower, trickster);
    }

    @Test
    void interruptedWithOnlyFeyflowerPatched() throws IOException {
        resumeAfterRestoring(trickster, feyflower);
    }

    private void resumeAfterRestoring(Path incomplete, Path complete) throws IOException {
        assertTrue(TricksterJarPatchService.patchMods(mods));
        Files.copy(backup(incomplete), incomplete, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        assertNull(read(incomplete, TricksterJarPatchService.MARKER));
        String before = sha(complete);
        assertTrue(TricksterJarPatchService.patchMods(mods));
        assertEquals(before, sha(complete));
        assertPatched(incomplete);
        assertEquals(originalOwo, sha(owo));
    }

    @Test
    void sameFilenameWithNewMetadataAndResourcesPreservesBothBackups() throws IOException {
        String firstRaw = sha(trickster);
        assertTrue(TricksterJarPatchService.patchMods(mods));
        Files.copy(backup(trickster), trickster, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        replace(trickster, Map.of("fabric.mod.json", raw -> {
            var metadata = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8)).getAsJsonObject();
            metadata.addProperty("version", "2.0.0-beta.123");
            return metadata.toString().getBytes(StandardCharsets.UTF_8);
        }), "custom.txt");
        String renewed = sha(trickster);
        assertTrue(TricksterJarPatchService.patchMods(mods));
        assertPatched(trickster);
        assertNotNull(read(trickster, "custom.txt"));
        assertEquals(firstRaw, sha(backup(trickster)));
        assertEquals(renewed, sha(trickster.resolveSibling("trickster.jar." + renewed + ".backup")));
    }

    @Test
    void missingDependencyLeavesBothUpstreamJarsIntact() throws IOException {
        String first = sha(trickster);
        String second = sha(feyflower);
        Files.delete(owo);
        assertFalse(TricksterJarPatchService.patchMods(mods));
        assertEquals(first, sha(trickster));
        assertEquals(second, sha(feyflower));
        assertFalse(Files.exists(backup(trickster)));
        assertFalse(Files.exists(backup(feyflower)));
    }

    @Test
    void mismatchedInjectionLeavesItsJarIntactAndStillRequiresBraid() throws IOException {
        replace(trickster, Map.of(MIXIN, raw -> {
            var node = new ClassNode();
            new ClassReader(raw).accept(node, 0);
            AnnotationNode injection = node.methods.stream().filter(m -> m.name.equals("applyKeybindContext"))
                    .findFirst().orElseThrow().visibleAnnotations.getFirst();
            injection.values.set(injection.values.indexOf("method") + 1, java.util.List.of("unrelated"));
            var writer = new ClassWriter(0);
            node.accept(writer);
            return writer.toByteArray();
        }), null);
        String changed = sha(trickster);
        assertTrue(TricksterJarPatchService.patchMods(mods));
        assertEquals(changed, sha(trickster));
        assertFalse(Files.exists(backup(trickster)));
        assertPatched(feyflower);
        assertEquals(originalOwo, sha(owo));
    }

    @Test
    void unresolvedUpstreamLinkStillPatches() throws IOException {
        replace(trickster, Map.of(MIXIN, raw -> {
            var node = new ClassNode();
            new ClassReader(raw).accept(node, 0);
            var probe = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "cmi$probe", "()V", null, null);
            probe.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "io/wispforest/owo/Owo",
                    "cmi$missing", "()V", false));
            probe.instructions.add(new InsnNode(Opcodes.RETURN));
            node.methods.add(probe);
            var writer = new ClassWriter(0);
            node.accept(writer);
            return writer.toByteArray();
        }), null);
        assertTrue(TricksterJarPatchService.patchMods(mods));
        assertPatched(trickster);
        assertPatched(feyflower);
    }

    @Test
    void modifiedCompiledJarIsRejectedButStillRequiresBraid() throws IOException {
        assertTrue(TricksterJarPatchService.patchMods(mods));
        replace(feyflower, Map.of(), "unexpected.txt");
        String before = sha(feyflower);
        assertTrue(TricksterJarPatchService.patchMods(mods));
        assertEquals(before, sha(feyflower));
    }

    private Path install(String mod) throws IOException {
        Path target = mods.resolve(mod + ".jar");
        return Files.copy(Path.of(System.getProperty("cmi.test." + mod)), target);
    }

    private static void assertPatched(Path jar) throws IOException {
        assertNotNull(read(jar, TricksterJarPatchService.MARKER));
        try (var file = new JarFile(jar.toFile())) {
            assertTrue(file.stream().noneMatch(entry -> entry.getName().contains("owo-sentinel")));
            var dependencies = TricksterJarPatchService.json(read(jar, "fabric.mod.json")).getAsJsonObject("depends");
            assertTrue(dependencies.has("cmi_braid_compat"));
            assertEquals("*", dependencies.get("owo").getAsString());
        }
    }

    private static String sha(Path target) throws IOException {
        return TricksterJarPatchService.sha256(target);
    }

    private static Path backup(Path jar) {
        return jar.resolveSibling(jar.getFileName() + ".backup");
    }

    private static byte[] read(Path jar, String entry) throws IOException {
        try (var file = new JarFile(jar.toFile())) {
            return TricksterJarPatchService.entry(file, entry);
        }
    }

    private static void replace(Path jar, Map<String, UnaryOperator<byte[]>> changes, String extra) throws IOException {
        Path temp = Files.createTempFile(jar.getParent(), "variant", ".tmp");
        try (var original = new JarFile(jar.toFile()); var output = new JarOutputStream(Files.newOutputStream(temp))) {
            for (var entries = original.entries(); entries.hasMoreElements();) {
                var entry = entries.nextElement();
                output.putNextEntry(new JarEntry(entry.getName()));
                byte[] data = TricksterJarPatchService.entry(original, entry);
                output.write(changes.getOrDefault(entry.getName(), UnaryOperator.identity()).apply(data));
                output.closeEntry();
            }
            if (extra != null) {
                output.putNextEntry(new JarEntry(extra));
                output.write(1);
                output.closeEntry();
            }
        }
        Files.move(temp, jar, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
}
