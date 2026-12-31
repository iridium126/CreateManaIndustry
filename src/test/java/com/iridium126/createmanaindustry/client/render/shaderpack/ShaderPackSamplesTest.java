package com.iridium126.createmanaindustry.client.render.shaderpack;

import static org.junit.jupiter.api.Assertions.*;

import com.iridium126.createmanaindustry.client.dlss.DlssPack;
import com.iridium126.createmanaindustry.client.particles.shaderpack.ShadowReceiverContract;
import com.iridium126.createmanaindustry.client.particles.shaderpack.StormMaterialInputs;
import com.iridium126.createmanaindustry.client.xessfg.XessFgPack;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Explicit local samples runner; archives are never embedded in the mod or required by normal tests. */
@Tag("shaderpack-samples")
class ShaderPackSamplesTest {
    private record Golden(String rawDigest,String riftFamily,String riftDigest,
            String cloudFamily,String cloudDigest,XessFgPack xess,String dlssDigest) {}
    private record ExtraReference(String sceneId,String family,boolean rift,boolean density,XessFgPack xess,
            boolean dlss,Integer distortionMode,String variant) {}

    /** Locally downloaded newer versions and new native-scene families; all other installed packs stay report-only. */
    private static final Map<String,ExtraReference> EXTRA_REFERENCES=Map.ofEntries(
        Map.entry("436cb36cd9af2f49a697c98b89d23b60f4d8e1814aef19a135c88e973c53523f",
                new ExtraReference("forward-alpha-blend","bsl",true,true,XessFgPack.BSL,true,2,"default")),
        Map.entry("f6f2b0d4674fbab5c6e25e5f4acbe1fa36a1f09aa8fbad9f6336877c9df3fd0c",
                new ExtraReference("forward-power","complementary",true,true,XessFgPack.COMPLEMENTARY,true,2,"default")),
        Map.entry("d65626b5b70faf7b449e1c0d8ebd0604b72742bc3085d1bb9eaae382432ea138",
                new ExtraReference("deferred-four-power","sildur",true,true,XessFgPack.SILDUR,true,3,"default")),
        Map.entry("fb016ca88cc66efff086c6ddae54f5aa9a14cd8d89bcf33a6a40864c5338d96f",
                new ExtraReference("forward-lighting-power","solas",true,true,XessFgPack.SOLAS,true,2,"default")),
        Map.entry("7aaea2d5ad0fdcc2bea5add58aebefe85325ef0411b4521ba3ae6eebb044f020",
                new ExtraReference("rethinking-forward-power","complementary",true,true,XessFgPack.COMPLEMENTARY,true,2,"rethinking")),
        Map.entry("cd5e5827374772180b8dc118768ead962b06a5cd1d49720657d4a1443275712e",
                new ExtraReference("makeup-linear","makeup",false,true,null,false,null,"default")),
        Map.entry("1e45d718b9a1f4d78835811af88df877ae600844a369e4704ea896646c2e6a29",
                new ExtraReference("kappa-linear-grading","kappa",false,false,null,false,7,"")),
        Map.entry("c2bd5bd87de16702f0dfdcd962184ce0c8386f7cb7a2330c3b36b997fbe051cd",
                new ExtraReference("vanilla-plus-linear-grading","vanilla-plus",false,false,null,false,7,"")),
        Map.entry("fb3a07d0be0fd5ee3ec8f534073dc9f1f78abfe71e7ca6d3963fa142bd1f7239",
                new ExtraReference("drdestens-linear","drdestens",true,false,null,false,null,"default")),
        Map.entry("7942a6702bd43567beea6072fc62cedab17fc6585ba2e05e85e9983e4ffc09e6",
                new ExtraReference("sdv-linear-tonemap","super-duper-vanilla",false,false,null,false,null,"")));

    private static final Map<String,Golden> GOLDEN=Map.of(
        "807b51800a84e402fca2e7ae0f5b8c60f3f84c75b4fc90cd3b57e51b056dd628",new Golden(
            "-",
            "bliss","dbcd304b9dbb0f83d3ce396efd59018d28c4735f9804192a74f8e93c315ddc9a",
            "bliss","15f7d0e95c54e829cf03abe58388ed1ebf86e0da3b4ec3f880f4ec3760d1830a",
            XessFgPack.BLISS,"491da521da0f28c1da9c554923caa1bb0987e591adcc24246a03231280cb1902"),
        "58ea9d5b9c7c4fd4dd2a210a75729d791768cbb81c04d291f90c555c68438646",new Golden(
            "-",
            "bsl","5a619fd7bed79e7a95de80c86bf3ec5d83caeaf1846a0d6a13ccf74ef4e88c34",
            "bsl","322e3aab7eacc3c0e5e041b2ac2b0b7a5eb30d29ffc6afaa1e680dbbb4f67d39",
            XessFgPack.BSL,"231091cfb6ccbba22fb6e71198e6105bba8da4b67b6cab6406f06acef3b97ab7"),
        "da43d77bf336ce3b0b6e818b48cb6146bc6679bdbaa84dbd0287a150d71f2142",new Golden(
            "-",
            "complementary","fa653b089487a2dcbaebbfdaa91e2facde2ede68d4e45b8d18177b2568585dd7",
            "complementary","a41736faefb36cfff60ee99d4706535f0e4581c7e19a08ed1b6a21a771fb87f3",
            XessFgPack.COMPLEMENTARY,"b0d18e9b9ce5d5b0e6fa4d8f2f0ca334a5f8cdf705ad6dad6885ae7e553124a0"),
        "abc648a9d5eea50059a71bfdebda4606dfcf53f2dfdce62ef702f1cd82fee408",new Golden(
            "-",
            "iteration-rp","003d58c16a109dee411996c29a93030d5e88e4739da0f201c110d8545f0bdbc2",
            "iteration-rp","1fd2867a2c20f606a72fcef54d6458957e75bc8c2dac441b1ebe7c24c2178b56",
            XessFgPack.ITERATION_RP,"a526e9e42a0ebc34759259fb3de981f42cc5b01106cbe69c9e19cd264c3c364d"),
        "9caab82da28453bda5ac4f9e4d88bedf3bbc01c3fbea5b9e2d095f81ecf96943",new Golden(
            "b1998b959260d593ea6bf67b8c279015a9413b6b5d4f18c881e6f7c6a0ab7bd2",
            "iteration","71834779e8b3ee1ab1d80819296c0f37ca2b823613a69dfcf4907368d12371da",
            "iteration","f42b1e3ee6491f091d49fdabbe412469bea057f73964b21edbae70875add833d",
            XessFgPack.ITERATION,"9a85d618e5fb3026a26238c696950af894a8897e6d493cd7e5e27ae1ea7baa7d"),
        "8dc071d0c4e6700283f5092c744092b8bf6793054456d2caf47256ce150758b8",new Golden(
            "-",
            "photon","476d5585b6e534f1483a6f650a36762e2be2204479ecab769c815efde7ecab21",
            "photon","8c726767b5a959c648e2e7405b09aa239b6e6d6000835c054274233e845ce6bc",
            XessFgPack.PHOTON,"705eadf2e1448bcd2f0e41616805b4e34ba0650000c7d133e66bd8f74dd5a5c8"),
        "a44e1d16845cecfe616e148c081bb0239ee4b377b6b03fe9a02cb41e13267764",new Golden(
            "-",
            "sildur","f7a702ecfa1c49f017adf2a5d89227c99ab50e281bcd0d1c11f26136b5b86098",
            "sildur","75b0482aa57247e6abb42b595136e276ed177d4f1711fbe8032185da7e6285f9",
            XessFgPack.SILDUR,"2f9bdd4aa954554839947ced300d923917841eb68281010a5cd7cf20babaf1c6"),
        "006360226d5eb97b9c6d3e2ac8f98ed72f1a788459d82f9fee3f6a3abf1bbd34",new Golden(
            "-",
            "solas","167b1904caf42b16002fab7ec15370de21d6aaed5b834efc659e0f72b9629be1",
            "solas","34358325a40c52fa9d03cb0a7a0d31a91af40a755ef8f0b70d5aa833c7c1fdd4",
            XessFgPack.SOLAS,"81c6ce397b7d7ac73b578022f87b4c69aa5f01d0112994e54d1aa3944044b925"),
        "3b4e3c249e052d6dd2f7250d2b66f15b39906a76c124b865d77bf9589add8219",new Golden(
            "-",
            "sundial-lite","bbb5af2709f9f4dcdd878bfed5d3fe51ac9ca984db81982812232378def42cbe",
            "sundial-lite","9c7059d74b1739a0d01596f28c73d14e798070f4d037f94600ab27d15e3131b8",
            XessFgPack.SUNDIAL,"0f627b8fed07a802492f457195d41571c8e4ba9dbe8492e0ae5a2306ffffa8df"));

    private static String editsDigest(Map<String,String> edits) {
        try {
            var hash=MessageDigest.getInstance("SHA-256");
            for (var entry:new TreeMap<>(edits).entrySet()) {
                hash.update(entry.getKey().getBytes(StandardCharsets.UTF_8));hash.update((byte)0);
                hash.update(entry.getValue().getBytes(StandardCharsets.UTF_8));hash.update((byte)0);
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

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

                | Sample | SHA256 (source) | Profile | Raw-layer preflight | World route | Buffers |
                | --- | --- | --- | --- | --- | --- |
                """);
        var riftReport = new StringBuilder("""
                # Native rift source matrix

                Source candidates only; not a real-client acceptance result.

                | Sample | Native sky | Result | Edited paths |
                | --- | --- | --- | --- |
                """);
        var coverageReport = new StringBuilder("""
                # Shader-pack capability coverage

                Per-capability preflight results; unavailable entries keep their failure anchor.
                """);
        var additionalCoverage = new StringBuilder("""
                # Additional installed shader-pack preflight

                Installed packs outside the fixed reference matrix; source preflight only.
                """);
        var additionalSamples = new ArrayList<ShaderPackPreflight.Sample>();
        int index = 0;
        for (Path file : files) {
            var inventory = ShaderPackInventory.readPack(file);
            var golden = GOLDEN.get(inventory.digest());
            if (golden == null) {
                var resolved = ShaderPackProfile.resolve(inventory);
                var entries = resolved.coverage().entries();
                assertEquals(10, entries.size(), file.toString());
                assertTrue(entries.stream().allMatch(entry -> !entry.detail().isBlank()), file.toString());
                var expected = EXTRA_REFERENCES.get(inventory.digest());
                if (expected != null) {
                    var scene = resolved.capabilities().nativeScene();
                    assertNotNull(scene, file + ": " + resolved.capabilities().evidence());
                    assertEquals(expected.sceneId(), scene.id(), file.toString());
                    assertEquals(expected.family(), scene.family(), file.toString());
                    assertTrue(resolved.families().stream().anyMatch(family -> family.id().equals(expected.family())),
                            file + ": " + resolved.families());
                    assertEquals(PackCapabilities.WorldPath.SCENE, resolved.capabilities().worldPath(), file.toString());
                    if (expected.rift()) {
                        assertTrue(resolved.rift().enabled(), file + ": " + resolved.rift().reason());
                        assertEquals(expected.variant(), resolved.rift().variant(), file.toString());
                    } else {
                        assertFalse(resolved.rift().enabled(), file.toString());
                    }
                    if (expected.density()) {
                        assertTrue(resolved.clouds().enabled(), file + ": " + resolved.clouds().reason());
                        assertEquals(expected.variant(), resolved.clouds().variant(), file.toString());
                    } else {
                        assertFalse(resolved.clouds().enabled(), file.toString());
                    }
                    assertEquals(expected.xess(), resolved.xessFg(), file.toString());
                    assertEquals(expected.dlss(), resolved.dlss() != null, file.toString());
                    if (expected.distortionMode() != null) {
                        assertNotNull(resolved.shadowDistortion(), file.toString());
                        assertEquals(expected.distortionMode().intValue(),
                                ShadowDistortionRegistry.resolve(inventory).glslMode(), file.toString());
                    } else {
                        assertNull(resolved.shadowDistortion(), file.toString());
                    }
                }
                additionalSamples.add(new ShaderPackPreflight.Sample(file.getFileName().toString(), inventory, resolved));
                additionalCoverage.append("\n## ").append(file.getFileName()).append("\n\n");
                for (var line : resolved.coverage().lines()) additionalCoverage.append("- ").append(line).append('\n');
                coverageReport.append("\n## ").append(file.getFileName()).append("\n\n");
                for (var line : resolved.coverage().lines()) coverageReport.append("- ").append(line).append('\n');
                // Extra installed packs never satisfy required reference coverage or rename equivalence checks.
                continue;
            }
            var sky = NativeRiftPatchPlan.prepare(inventory);
            var profile = XessFgPack.detect(inventory);
            assertNotNull(profile, file + ": reference sample lost its XeSS profile");
            assertTrue(sky.enabled(), file + ": " + sky.reason());
            assertNotNull(profile.coordinates(new DefaultPackOptions(), 7, 1920, 1080, 0, false, 1), file.toString());
            missing.remove(profile);

            var raw = RawLayerPatchPlan.prepare(inventory);
            var caps = PackCapabilities.detect(inventory, raw);
            assertNotEquals(PackCapabilities.WorldPath.BASELINE, caps.worldPath(),
                    file + ": no native world candidate for " + profile);
            if (profile == XessFgPack.ITERATION) assertTrue(raw.enabled(), raw.reason());
            else assertFalse(raw.enabled(), file + ": unexpected raw layer patch " + raw.reason());
            for (var edit : raw.edits().keySet()) {
                var withoutRaw = new TreeMap<>(inventory.sources());
                withoutRaw.remove(edit);
                assertFalse(RawLayerPatchPlan.prepare(ShaderPackInventory.of(withoutRaw)).enabled(),
                        file + " accepted missing raw edit source " + edit);
            }

            var receiver = ShadowReceiverContract.resolve(inventory);
            if (!receiver.pack().equals(ShadowReceiverContract.UNKNOWN)) {
                missingFixedReceivers.remove(profile);
                assertEquals(profile == XessFgPack.BSL, receiver.forward(), receiver.pack());
                var extended = new TreeMap<>(inventory.sources());
                extended.put("cmi_contract_test.fsh", "// changed");
                assertEquals(receiver, ShadowReceiverContract.resolve(ShaderPackInventory.of(extended)), receiver.pack());
                var erased = new TreeMap<String, String>();
                inventory.sources().forEach((path, source) -> erased.put(path, "// changed"));
                assertFalse(ShadowReceiverContract.resolve(ShaderPackInventory.of(erased)).forward(), receiver.pack());
            }
            var nativeSky = verifyNativeRiftAndClouds(file, inventory, raw, sky.family());
            var resolved = ShaderPackProfile.resolve(inventory);
            assertEquals(raw.reason(), resolved.rawLayers().reason(), file.toString());
            assertEquals(raw.edits(), resolved.rawLayers().edits(), file.toString());
            assertEquals(nativeSky.family(), resolved.rift().family(), file.toString());
            assertEquals(nativeSky.edits(), resolved.rift().edits(), file.toString());
            assertTrue(resolved.clouds().enabled(), file + ": profile clouds " + resolved.clouds().reason());
            assertEquals(caps, resolved.capabilities(), file.toString());
            assertEquals(profile, resolved.xessFg(), file.toString());
            assertEquals(receiver, resolved.receiver(), file.toString());
            assertEquals(StormMaterialInputs.supported(receiver.pack()), resolved.materialInterfaceSupported(), file.toString());
            assertEquals(StormMaterialInputs.tileBodies(receiver.pack()), resolved.tileBodies(), file.toString());
            int distortionMode=switch(profile){
                case BLISS, SILDUR -> 3;
                case BSL, COMPLEMENTARY, SOLAS -> 2;
                case ITERATION -> 5;
                case PHOTON -> 1;
                case SUNDIAL -> 4;
                case ITERATION_RP -> -1;
            };
            if (distortionMode<0) {
                assertNull(resolved.shadowDistortion(), file.toString());
                assertTrue(resolved.rtwWarpSource(), file.toString());
            } else {
                assertNotNull(resolved.shadowDistortion(), file.toString());
                assertEquals(distortionMode, ShadowDistortionRegistry.resolve(inventory).glslMode(), file.toString());
                if (profile == XessFgPack.SILDUR)
                    assertEquals(1f / 6f, ShadowDistortionRegistry.resolve(inventory).depthScale(), 1e-6f, file.toString());
            }
            assertEquals(golden.rawDigest(),resolved.rawLayers().edits().isEmpty()?"-":editsDigest(resolved.rawLayers().edits()),file.toString());
            assertEquals(golden.riftFamily(),resolved.rift().family(),file.toString());
            assertEquals(golden.riftDigest(),editsDigest(resolved.rift().edits()),file.toString());
            assertEquals(golden.cloudFamily(),resolved.clouds().family(),file.toString());
            assertEquals(golden.cloudDigest(),editsDigest(resolved.clouds().edits()),file.toString());
            assertEquals(golden.xess(),resolved.xessFg(),file.toString());
            assertEquals(golden.dlssDigest(),resolved.dlss()==null?"-":editsDigest(resolved.dlss().sources()),file.toString());
            riftReport.append('|').append(file.getFileName()).append('|').append(nativeSky.family()).append('|')
                    .append(nativeSky.reason()).append('|').append(nativeSky.edits().keySet()).append("|\n");

            Path renamed = temp.resolve("unrelated-" + index + ".zip");
            Files.copy(file, renamed);
            assertEquivalent(inventory, sky, profile, raw, caps, ShaderPackInventory.readPack(renamed));

            Path folder = Files.createDirectory(temp.resolve("unpacked-" + index++));
            for (var entry : inventory.sources().entrySet()) {
                Path dest = folder.resolve(entry.getKey()).normalize();
                assertTrue(dest.startsWith(folder), "Archive path escaped its shader root: " + entry.getKey());
                Files.createDirectories(dest.getParent());
                Files.writeString(dest, entry.getValue());
            }
            assertEquivalent(inventory, sky, profile, raw, caps, ShaderPackInventory.readPack(folder));

            for (var edit : raw.edits().entrySet()) {
                assertTrue(inventory.sources().containsKey(edit.getKey()));
                assertNotEquals(inventory.source(edit.getKey()), edit.getValue());
            }
            if (raw.rawLayers()) {
                var occupied = new HashMap<>(inventory.sources());
                occupied.put("composite.fsh", inventory.source("composite.fsh") + "\nuniform sampler2D colortex9;\n");
                var shifted = RawLayerPatchPlan.prepare(ShaderPackInventory.of(occupied));
                assertTrue(shifted.enabled(), shifted.reason());
                assertTrue(shifted.rawLayers());
                assertNotEquals(9, shifted.mistBuffer());
                assertNotEquals(9, shifted.glowBuffer());
                assertTrue(shifted.edits().get("composite.fsh").contains("uniform sampler2D colortex9;"));
            }

            if (resolved.dlss() != null) {
                var dlssBase = new TreeMap<>(inventory.sources());
                dlssBase.putAll(raw.edits());
                dlssBase.putAll(nativeSky.edits());
                dlssBase.putAll(resolved.clouds().edits());
                for (var path : resolved.dlss().sources().keySet()) {
                    var without = new TreeMap<>(dlssBase);
                    without.remove(path);
                    assertNull(DlssPack.detect(ShaderPackInventory.of(without), resolved.xessFg()),
                            file + " accepted missing DLSS edit source " + path);
                }
            }
            coverageReport.append("\n## ").append(file.getFileName()).append("\n\n");
            for (var line : resolved.coverage().lines()) coverageReport.append("- ").append(line).append('\n');

            report.append('|').append(file.getFileName()).append('|').append(inventory.digest()).append('|')
                    .append(profile).append('|').append(raw.reason()).append('|').append(caps.worldPath())
                    .append('|').append(inventory.colorBuffers()).append("|\n");
        }
        assertTrue(missing.isEmpty(), "Missing source profiles in " + directory + ": " + missing);
        assertTrue(missingFixedReceivers.isEmpty(), "Missing exact MODEL shadow-receiver samples: " + missingFixedReceivers);
        Path output = Files.createDirectories(Path.of("build/reports/shaderpack"));
        Files.writeString(output.resolve("source-matrix.md"), report.toString());
        Files.writeString(output.resolve("rift-source-matrix.md"), riftReport.toString());
        Files.writeString(output.resolve("capability-coverage.md"), coverageReport.toString());
        Files.writeString(output.resolve("additional-packs.md"), additionalCoverage + "\n\n"
                + ShaderPackPreflight.batchMarkdown(additionalSamples));
    }

    private static void assertEquivalent(ShaderPackInventory original, NativeRiftPatchPlan sky,
                                         XessFgPack profile, RawLayerPatchPlan raw, PackCapabilities caps,
                                         ShaderPackInventory copy) {
        assertEquals(original.digest(), copy.digest());
        var copySky = NativeRiftPatchPlan.prepare(copy);
        assertEquals(sky.family(), copySky.family());
        assertEquals(sky.edits(), copySky.edits());
        assertEquals(profile, XessFgPack.detect(copy));
        var copyRaw = RawLayerPatchPlan.prepare(copy);
        assertEquals(raw.reason(), copyRaw.reason());
        assertEquals(raw.edits(), copyRaw.edits());
        assertEquals(caps, PackCapabilities.detect(copy, copyRaw));
    }

    private static NativeRiftPatchPlan verifyNativeRiftAndClouds(Path file, ShaderPackInventory inventory,
                                                                 RawLayerPatchPlan raw, String family) {
        // Match ShaderPackProfile: raw layers first, then Rift, then independent density.
        var combined = new TreeMap<>(inventory.sources());
        combined.putAll(raw.edits());
        var sky = NativeRiftPatchPlan.prepare(ShaderPackInventory.of(combined));
        assertTrue(sky.enabled(), file + ": " + sky.reason());
        assertEquals(family, sky.family(), file.toString());

        var skySources = new TreeMap<>(combined);
        skySources.putAll(sky.edits());
        for (var edit : sky.edits().keySet()) {
            var without = new TreeMap<>(combined);
            without.remove(edit);
            var rejected = NativeRiftPatchPlan.prepare(ShaderPackInventory.of(without));
            assertFalse(rejected.enabled(), file + " accepted missing sky edit source " + edit);
        }
        var density = StormCloudDensityPatchPlan.prepare(ShaderPackInventory.of(skySources));
        assertTrue(density.enabled(), file + ": " + density.reason());
        for (var edit : density.edits().entrySet()) {
            assertFalse(edit.getValue().contains("cmiStormCloudPosition"));
            var broken = new TreeMap<>(skySources);
            broken.remove(edit.getKey());
            var rejected = StormCloudDensityPatchPlan.prepare(ShaderPackInventory.of(broken));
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
