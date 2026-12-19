package com.iridium126.createmanaindustry.mixin;

import static org.junit.jupiter.api.Assertions.*;

import com.electronwill.nightconfig.toml.TomlParser;
import com.google.gson.JsonParser;
import com.iridium126.createmanaindustry.infrastructure.config.ExperimentalStartup.Settings;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig.HexJitMode;
import com.iridium126.createmanaindustry.infrastructure.loading.OptionalModVersions;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import net.neoforged.neoforgespi.language.IModFileInfo;
import net.neoforged.neoforgespi.language.IModInfo;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

class MixinRegistrationTest {
    @Test void mistHooksStayEnabledWithoutPackageSimulation() {
        var off = new Settings(false, false, HexJitMode.OFF);
        for (var hook : List.of("render.MistChunkMixin", "render.MistContraptionMixin", "render.MistControllerAccessor"))
            assertTrue(MixinGroups.of(MixinGroups.ROOT + hook).enabled(true,off,id -> null));
    }

    @Test
    void everyMixinHasOneRegistrationAndGroup() throws Exception {
        var manifestEntries = new HashSet<String>();
        try (var metadata = resource("META-INF/neoforge.mods.toml")) {
            List<com.electronwill.nightconfig.core.Config> declarations = new TomlParser().parse(
                    new InputStreamReader(metadata, StandardCharsets.UTF_8)).get("mixins");
            assertEquals(2, declarations.size());
            for (var declaration : declarations) {
                String config = declaration.get("config");
                boolean jit = config.equals("createmanaindustry.hexjit.mixins.json");
                try (var input = resource(config)) {
                    var manifest = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
                    assertEquals(CMIMixinPlugin.class.getName(), manifest.get("plugin").getAsString());
                    assertTrue(manifest.get("required").getAsBoolean(), config);
                    assertEquals(1, manifest.getAsJsonObject("injectors").get("defaultRequire").getAsInt());
                    if (jit) assertEquals(1, manifest.get("priority").getAsInt());
                    String prefix = manifest.get("package").getAsString() + ".";
                    for (String side : List.of("mixins", "client")) {
                        if (!manifest.has(side)) continue;
                        for (var entry : manifest.getAsJsonArray(side)) {
                            String mixin = prefix + entry.getAsString();
                            assertTrue(manifestEntries.add(mixin), "Duplicate Mixin " + mixin);
                            var group = MixinGroups.of(mixin);
                            assertNotNull(group, "Missing group for " + mixin);
                            assertEquals(jit, group == MixinGroups.HEX_JIT, mixin);
                            if (group.clientOnly) assertEquals("client", side, mixin);
                            if (group == MixinGroups.PACKAGE_SERVER || group == MixinGroups.PACKAGE_SHARED)
                                assertEquals("mixins", side, mixin);
                            verifyTargetSide(mixin, side);
                        }
                    }
                }
            }
        }
        for (String name : MixinGroups.overrides()) {
            assertTrue(manifestEntries.contains(MixinGroups.ROOT + name), "Unused Mixin rule " + name);
        }
        Path classes = Path.of(CMIMixinPlugin.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Set<String> compiledMixins = new HashSet<>();
        try (var files = Files.walk(classes.resolve(MixinGroups.ROOT.replace('.', '/')))) {
            for (Path path : files.filter(file -> file.toString().endsWith(".class")).toList()) {
                try (var input = Files.newInputStream(path)) {
                    var node = read(input);
                    if (node.invisibleAnnotations != null && node.invisibleAnnotations.stream()
                            .anyMatch(annotation -> annotation.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;")))
                        compiledMixins.add(node.name.replace('/', '.'));
                }
            }
        }
        assertEquals(compiledMixins, manifestEntries);
    }

    @Test
    void startupGroupsRespectOptionalDependenciesAndPhysicalSides() {
        var server = new Settings(true, false, HexJitMode.PROFILE);
        var client = new Settings(false, true, HexJitMode.AUTO);
        var off = new Settings(false, false, HexJitMode.OFF);
        var all = mods("99.0", "create", "hexcasting", "iris", "sable");
        assertTrue(MixinGroups.PACKAGE_SERVER.enabled(true, server, all));
        assertFalse(MixinGroups.PACKAGE_CLIENT.enabled(true, server, all));
        assertTrue(MixinGroups.PACKAGE_SABLE.enabled(true, client, all));
        assertFalse(MixinGroups.PACKAGE_SABLE.enabled(false, client, all));
        assertFalse(MixinGroups.PACKAGE_SABLE.enabled(true, client, mods("99.0", "create")));
        assertTrue(MixinGroups.PACKAGE_SHARED.enabled(false, server, all));
        assertTrue(MixinGroups.PACKAGE_SHARED.enabled(true, client, all));
        assertFalse(MixinGroups.PACKAGE_SHARED.enabled(true, off, all));
        assertFalse(MixinGroups.HEX_JIT.enabled(true, off, all));
        assertTrue(MixinGroups.HEX_JIT.enabled(false, server, all));
        assertFalse(MixinGroups.HEX_JIT.enabled(false, server, mods("99.0", "hexal")));
        assertTrue(MixinGroups.HEX_SABLE.enabled(true, off, all));
        assertFalse(MixinGroups.HEX_SABLE.enabled(false, off, all));
        assertFalse(MixinGroups.HEX_SABLE.enabled(true, off, mods("99.0", "hexcasting")));
        assertTrue(MixinGroups.IRIS_HEX.enabled(true, off, all));
        assertFalse(MixinGroups.IRIS_HEX.enabled(true, off, mods("99.0", "iris")));
        assertTrue(MixinGroups.IRIS.enabled(true, off, mods("99.0", "iris")));
        assertFalse(MixinGroups.IRIS.enabled(false, off, mods("99.0", "iris")));
        assertFalse(MixinGroups.JEI.enabled(true, off, all));
        assertFalse(MixinGroups.SODIUM.enabled(true, off, all));
        assertFalse(MixinGroups.SODIUM.enabled(true, off, mods("0.8.12+mc1.21.1", "sodium")));
        assertTrue(MixinGroups.SODIUM.enabled(true, off, mods("0.8.13+mc1.21.1", "sodium")));
        assertTrue(MixinGroups.SODIUM.enabled(true, off, mods("0.8.14+mc1.21.1", "sodium")));
        assertFalse(MixinGroups.SODIUM.enabled(false, off, mods("0.8.13+mc1.21.1", "sodium")));
        assertFalse(MixinGroups.FEATHER_SHADOWS.enabled(true, off,
                modVersions(Map.of("iris", "1.8.14-beta.1", "sodium", "0.8.12+mc1.21.1"))));
        assertTrue(MixinGroups.FEATHER_SHADOWS.enabled(true, off,
                modVersions(Map.of("iris", "1.8.14-beta.1", "sodium", "0.8.13+mc1.21.1"))));
        assertFalse(MixinGroups.FEATHER_SHADOWS.enabled(true, off,
                mods("0.8.13+mc1.21.1", "sodium")));
        assertFalse(MixinGroups.TRICKSTER.enabled(false, off, mods("2.0.0-beta.55", "trickster")));
        assertTrue(MixinGroups.TRICKSTER.enabled(false, off, mods("2.0.0-beta.56", "trickster")));
        assertFalse(MixinGroups.HEX.enabled(false, off, mods("0.12.0-devel-pre-63", "hexcasting")));
        assertTrue(MixinGroups.HEX.enabled(false, off, mods("0.12.0-devel-pre-64", "hexcasting")));
        assertFalse(MixinGroups.BITS_AND_BOBS.enabled(false, off,
                mods("2.1.8", "bits_n_bobs", "trickster")));
        assertTrue(MixinGroups.BITS_AND_BOBS.enabled(false, off,
                mods("2.1.9-beta", "bits_n_bobs", "trickster")));
        assertFalse(MixinGroups.VOXY.enabled(true, off, mods("0.2.14", "voxy")));
        assertTrue(MixinGroups.VOXY.enabled(true, off, mods("0.2.15-beta+1.21.1-neoforge", "voxy")));
        assertFalse(MixinGroups.JEI.enabled(true, off, mods("19.38.0", "jei")));
        assertTrue(MixinGroups.JEI.enabled(true, off, mods("19.39.0.368", "jei")));
        assertFalse(MixinGroups.IRIS.enabled(true, off, mods("1.8.13", "iris")));
        assertTrue(MixinGroups.IRIS.enabled(true, off, mods("1.8.14-beta.1+mc1.21.1", "iris")));
        assertTrue(OptionalModVersions.supports(OptionalModVersions.HEXPARSE,
                modFile("hexparse", "1.21.1-1.11.2.pre53.fix2")));
        assertFalse(OptionalModVersions.supports(OptionalModVersions.HEXPARSE,
                modFile("hexparse", "1.21.1-1.11.2.pre52")));
        assertTrue(OptionalModVersions.supports(OptionalModVersions.ARS_NOUVEAU,
                modFile("ars_nouveau", "5.13.0.1389")));
        assertFalse(OptionalModVersions.supports(OptionalModVersions.ARS_NOUVEAU,
                modFile("ars_nouveau", "5.12.9")));
        assertTrue(OptionalModVersions.supports(OptionalModVersions.HEXAL,
                modFile("hexal", "0.3.1-NEOFORGE-DEVEL-pre-15")));
        assertFalse(OptionalModVersions.supports(OptionalModVersions.HEXAL,
                modFile("hexal", "0.3.1-NEOFORGE-DEVEL-pre-14")));
        var legacySable = mods("2.0.5", "create", "sable");
        assertFalse(MixinGroups.SABLE.enabled(false, server, legacySable));
        assertFalse(MixinGroups.PACKAGE_SABLE.enabled(true, client, legacySable));
        assertTrue(MixinGroups.SABLE.enabled(false, server, mods("2.0.6", "sable")));
        assertTrue(MixinGroups.SABLE.enabled(false, server, mods("2.1.0", "sable")));
        assertTrue(MixinGroups.BIOTECH.enabled(false, server, mods("2.0.1", "create_biotech")));
        assertFalse(MixinGroups.BIOTECH.enabled(false, server, mods("2.0.0", "create_biotech")));
        assertTrue(MixinGroups.BIOTECH.enabled(false, server, mods("2.1.0", "create_biotech")));
        assertFalse(MixinGroups.BIOTECH.enabled(false, server, mods("2.0.1", "create")));
    }

    @Test
    void modelShadowFrustumAccessorsLoadWithIrisAndGpuPackagesOff() {
        var off = new Settings(false, false, HexJitMode.OFF);
        var irisOnly = mods("99.0", "iris");
        var noIris = mods("99.0");
        for (String name : List.of("PackageAdvancedFrustumAccessor", "PackageBoxFrustumAccessor",
                "PackageSafeFrustumAccessor", "PackageBoxCullerAccessor")) {
            var group = MixinGroups.of(MixinGroups.ROOT + "iris." + name);
            assertTrue(group.enabled(true, off, irisOnly), name);
            assertFalse(group.enabled(false, off, irisOnly), name);
            assertFalse(group.enabled(true, off, noIris), name);
        }

        var packageShadow = MixinGroups.of(MixinGroups.ROOT + "iris.PackageShadowRenderMixin");
        assertFalse(packageShadow.enabled(true, off, mods("99.0", "iris", "create")));
    }

    private static Function<String, IModFileInfo> mods(String version, String... ids) {
        var present = Set.of(ids);
        return id -> present.contains(id) ? modFile(id, version) : null;
    }

    private static Function<String, IModFileInfo> modVersions(Map<String, String> versions) {
        return id -> versions.containsKey(id) ? modFile(id, versions.get(id)) : null;
    }

    private static IModFileInfo modFile(String modId, String version) {
        var info = (IModInfo) java.lang.reflect.Proxy.newProxyInstance(IModInfo.class.getClassLoader(),
                new Class<?>[]{IModInfo.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getModId" -> modId;
                    case "getVersion" -> new DefaultArtifactVersion(version);
                    case "getDependencies", "getForgeFeatures" -> List.of();
                    case "toString" -> modId + "@" + version;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
        return (IModFileInfo) java.lang.reflect.Proxy.newProxyInstance(IModFileInfo.class.getClassLoader(),
                new Class<?>[]{IModFileInfo.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getMods" -> List.of(info);
                    case "toString" -> "modFile:" + modId;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }

    private static void verifyTargetSide(String mixin, String side) throws IOException {
        if (!side.equals("mixins")) return;
        try (var input = resource(mixin.replace('.', '/') + ".class")) {
            var annotation = read(input).invisibleAnnotations.stream()
                    .filter(value -> value.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;")).findFirst().orElseThrow();
            for (int i = 0; i < annotation.values.size(); i += 2) {
                if (!Set.of("value", "targets").contains(annotation.values.get(i))) continue;
                for (Object target : (List<?>) annotation.values.get(i + 1)) {
                    String name = target.toString().replace('.', '/');
                    assertFalse(name.contains("net/minecraft/client/") || name.contains("com/mojang/blaze3d/"), mixin);
                }
            }
        }
    }

    private static ClassNode read(InputStream input) throws IOException {
        var node = new ClassNode();
        new ClassReader(input).accept(node, ClassReader.SKIP_CODE);
        return node;
    }

    private static InputStream resource(String name) {
        var input = MixinRegistrationTest.class.getClassLoader().getResourceAsStream(name);
        assertNotNull(input, name);
        return input;
    }
}
