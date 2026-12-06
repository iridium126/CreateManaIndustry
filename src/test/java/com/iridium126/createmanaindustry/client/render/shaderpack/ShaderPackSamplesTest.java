package com.iridium126.createmanaindustry.client.render.shaderpack;

import static org.junit.jupiter.api.Assertions.*;

import com.iridium126.createmanaindustry.client.particles.shaderpack.ShadowReceiverContract;
import com.iridium126.createmanaindustry.client.xessfg.XessFgPack;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Explicit local samples runner; archives are never embedded in the mod or required by normal tests. */
@Tag("shaderpack-samples")
class ShaderPackSamplesTest {
    @Test void sourceProfilesAndPatchesSurviveArchiveRenameAndUnpacking(@TempDir Path temp) throws IOException {
        Path directory = Path.of(System.getProperty("cmi.shaderpack.samples", "run/shaderpacks"));
        assertTrue(Files.isDirectory(directory), "Missing shader-pack sample directory: " + directory);
        List<Path> files;
        try (var stream = Files.list(directory)) {
            files = stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip"))
                    .sorted().toList();
        }
        var missing = EnumSet.allOf(XessFgPack.class);
        var missingFixedReceivers = EnumSet.allOf(XessFgPack.class);
        var report = new StringBuilder("""
                # Local shader-pack source matrix

                Static source preflight only; this does not certify client visuals or compiled pipelines.

                | Sample | SHA256 (source) | Profile | Colored-light preflight | World route | Buffers |
                | --- | --- | --- | --- | --- | --- |
                """);
        var riftReport = new StringBuilder("""
                # Native rift source matrix

                Source candidates only; not a real-client acceptance result.

                | Sample | Native sky | Result | Edited paths |
                | --- | --- | --- | --- |
                """);
        int index = 0;
        for (Path file : files) {
            var inventory = ShaderPackInventory.readPack(file);
            var sky = NativeRiftPatchPlan.prepare(inventory);
            var profile = XessFgPack.detect(inventory, sky.family());
            if (profile == null) {
                // Unrelated installed packs cannot satisfy coverage for a supported source profile.
                continue;
            }
            assertTrue(sky.enabled(), file + ": " + sky.reason());
            assertNotNull(profile.coordinates(new DefaultPackOptions(), 7, 1920, 1080, 0, false, 1), file.toString());
            missing.remove(profile);

            var plan = ShaderPatchPlan.prepare(inventory);
            var caps = PackCapabilities.detect(inventory, plan);
            assertNotEquals(PackCapabilities.WorldPath.BASELINE, caps.worldPath(),
                    file + ": no native world candidate for " + profile);

            var receiver = ShadowReceiverContract.resolve(inventory);
            if (!receiver.pack().equals("unknown/modified")) {
                missingFixedReceivers.remove(profile);
                assertEquals(profile == XessFgPack.BSL, receiver.forward(), receiver.pack());
                var modified = new TreeMap<>(inventory.sources());
                modified.put("cmi_contract_test.fsh", "// changed");
                assertFalse(ShadowReceiverContract.resolve(ShaderPackInventory.of(modified)).forward(), receiver.pack());
            }
            var nativeSky = verifyNativeRiftAndClouds(file, inventory, plan, sky.family());
            riftReport.append('|').append(file.getFileName()).append('|').append(nativeSky.family()).append('|')
                    .append(nativeSky.reason()).append('|').append(nativeSky.edits().keySet()).append("|\n");

            Path renamed = temp.resolve("unrelated-" + index + ".zip");
            Files.copy(file, renamed);
            assertEquivalent(inventory, sky, profile, plan, caps, ShaderPackInventory.readPack(renamed));

            Path folder = Files.createDirectory(temp.resolve("unpacked-" + index++));
            for (var entry : inventory.sources().entrySet()) {
                Path dest = folder.resolve(entry.getKey()).normalize();
                assertTrue(dest.startsWith(folder), "Archive path escaped its shader root: " + entry.getKey());
                Files.createDirectories(dest.getParent());
                Files.writeString(dest, entry.getValue());
            }
            assertEquivalent(inventory, sky, profile, plan, caps, ShaderPackInventory.readPack(folder));

            if (inventory.sources().containsKey("include/lighting/lpv/light_colors.glsl")) {
                assertTrue(plan.enabled(), file + ": " + plan.reason());
            }
            for (var edit : plan.edits().entrySet()) {
                assertTrue(inventory.sources().containsKey(edit.getKey()));
                assertNotEquals(inventory.source(edit.getKey()), edit.getValue());
            }
            if (plan.rawLayers()) {
                var occupied = new HashMap<>(inventory.sources());
                occupied.put("composite.fsh", inventory.source("composite.fsh") + "\nuniform sampler2D colortex9;\n");
                var shifted = ShaderPatchPlan.prepare(ShaderPackInventory.of(occupied));
                assertTrue(shifted.enabled(), shifted.reason());
                assertTrue(shifted.rawLayers());
                assertNotEquals(9, shifted.mistBuffer());
                assertNotEquals(9, shifted.glowBuffer());
                assertTrue(shifted.edits().get("composite.fsh").contains("uniform sampler2D colortex9;"));
            }

            report.append('|').append(file.getFileName()).append('|').append(inventory.digest()).append('|')
                    .append(profile).append('|').append(plan.reason()).append('|').append(caps.worldPath())
                    .append('|').append(inventory.colorBuffers()).append("|\n");
        }
        assertTrue(missing.isEmpty(), "Missing source profiles in " + directory + ": " + missing);
        assertTrue(missingFixedReceivers.isEmpty(), "Missing exact MODEL shadow-receiver samples: " + missingFixedReceivers);
        Path output = Files.createDirectories(Path.of("build/reports/shaderpack"));
        Files.writeString(output.resolve("source-matrix.md"), report.toString());
        Files.writeString(output.resolve("rift-source-matrix.md"), riftReport.toString());
    }

    private static void assertEquivalent(ShaderPackInventory original, NativeRiftPatchPlan sky,
                                         XessFgPack profile, ShaderPatchPlan plan, PackCapabilities caps,
                                         ShaderPackInventory copy) {
        assertEquals(original.digest(), copy.digest());
        var copySky = NativeRiftPatchPlan.prepare(copy);
        assertEquals(sky.family(), copySky.family());
        assertEquals(sky.edits(), copySky.edits());
        assertEquals(profile, XessFgPack.detect(copy, copySky.family()));
        var copyPlan = ShaderPatchPlan.prepare(copy);
        assertEquals(plan.family(), copyPlan.family());
        assertEquals(plan.edits(), copyPlan.edits());
        assertEquals(caps, PackCapabilities.detect(copy, copyPlan));
    }

    private static NativeRiftPatchPlan verifyNativeRiftAndClouds(Path file, ShaderPackInventory inventory,
                                                                 ShaderPatchPlan colored, String family) {
        // Match ShaderPackSession: colored-light edits first, then Rift, then independent density.
        var combined = new TreeMap<>(inventory.sources());
        combined.putAll(colored.edits());
        var sky = NativeRiftPatchPlan.prepare(ShaderPackInventory.of(combined));
        assertTrue(sky.enabled(), file + ": " + sky.reason());
        assertEquals(family, sky.family(), file.toString());

        var skySources = new TreeMap<>(combined);
        skySources.putAll(sky.edits());
        var density = StormCloudDensityPatchPlan.prepare(ShaderPackInventory.of(skySources), sky.family());
        assertTrue(density.enabled(), file + ": " + density.reason());
        for (var edit : density.edits().entrySet()) {
            assertFalse(edit.getValue().contains("cmiStormCloudPosition"));
            var broken = new TreeMap<>(skySources);
            broken.remove(edit.getKey());
            var rejected = StormCloudDensityPatchPlan.prepare(ShaderPackInventory.of(broken), sky.family());
            assertFalse(rejected.enabled(), file + " partial density candidate");
            assertTrue(rejected.edits().isEmpty());
        }

        var formatted = new TreeMap<String, String>();
        combined.forEach((path, source) -> formatted.put(path, "/* loader/version annotation is not an identity */\n"
                + source.replace("\r\n", "\n").replace("\n", "\r\n").replace("\t", "    ")));
        var formatPlan = NativeRiftPatchPlan.prepare(ShaderPackInventory.of(formatted));
        assertTrue(formatPlan.enabled(), file + ": " + formatPlan.reason());
        assertEquals(sky.family(), formatPlan.family());

        for (var edit : sky.edits().entrySet()) {
            var ambiguous = new TreeMap<>(combined);
            String original = combined.get(edit.getKey());
            ambiguous.put(edit.getKey(), original + "\n" + original);
            var rejected = NativeRiftPatchPlan.prepare(ShaderPackInventory.of(ambiguous));
            assertFalse(rejected.enabled(), file + " accepted duplicated anchors in " + edit.getKey());
            assertTrue(rejected.edits().isEmpty());
            assertNotEquals(original, edit.getValue());
        }
        for (String cache : List.of("program/d0_sky_map.fsh", "program/d4a_generate_sky_sh.csh", "dimensions/deferred.fsh")) {
            assertFalse(sky.edits().containsKey(cache), "Localized Rift must not enter an environment cache: " + cache);
        }
        return sky;
    }

    private static class DefaultPackOptions implements XessFgPack.Options {
        @Override public boolean flag(String key, boolean fallback) { return fallback; }
        @Override public float number(String key, float fallback) { return fallback; }
    }
}
