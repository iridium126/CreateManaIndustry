package com.iridium126.createmanaindustry.bootstrap;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.zip.ZipInputStream;

final class UpstreamOwoPatch {
    static final String SUPPORT = "com/iridium126/createmanaindustry/braid/";
    static final String COMPONENT = "io/wispforest/owo/ui/component/BraidComponent";
    static final String DRAW_ACCESSOR = "io/wispforest/owo/mixin/ui/access/DrawContextAccessor";
    static final String DRAW_INVOKER = "io/wispforest/owo/mixin/ui/DrawContextInvoker";
    static final String SOUNDS = "io/wispforest/owo/ui/util/UISounds";
    private static final String CONFIG = "io/wispforest/owo/config/ConfigWrapper";
    private static final String TEMPLATE_CLASS =
            "com/iridium126/createmanaindustry/bootstrap/TricksterKeyBindingPatch";
    private static final String MIXIN_CLASS = "dev/enjarai/trickster/mixin/client/key/KeyBindingMixin";
    private static final String MANA_STORAGE = "dev/enjarai/trickster/spell/mana/storage/PlayerInventoryManaStorage";
    private static final String HTML_EXPORTER = "fish/trans/feyflower/client/html/HtmlBookExporter";
    private static final String WEB_IMAGE_RENDERER = "fish/trans/feyflower/client/html/WebImageRenderer";
    private static final String COMPONENT_ACCESSOR = "dev/enjarai/trickster/mixin/client/owo/BraidComponentAccessor";
    private static final String WORLD_MIXIN = "dev/enjarai/trickster/mixin/chunk_pinning/ServerWorldMixin";
    private static final String WRAP = "Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;";
    private static final String MAP_GET = "Ljava/util/Map;get(Ljava/lang/Object;)Ljava/lang/Object;";
    private static final String MAP_PUT = "Ljava/util/Map;put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;";
    private static final String OPERATION = "Lcom/llamalad7/mixinextras/injector/wrapoperation/Operation;";
    private static final String MAP_OBJECT = "Ljava/util/Map;Ljava/lang/Object;";
    private static final String OBJECT = "Ljava/lang/Object;";
    private static final String KEY = "Lnet/minecraft/class_3675$class_306;";
    private static final List<KeyRule> KEYS = List.of(
            new KeyRule("applyKeybindContext", "method_1420", MAP_GET, "(" + MAP_OBJECT + OPERATION + ")" + OBJECT),
            new KeyRule("applyKeybindContext2", "method_1416", MAP_GET, "(" + MAP_OBJECT + OPERATION + ")" + OBJECT),
            new KeyRule("skipAddingContextualKeys", "method_1426", MAP_PUT,
                    "(" + MAP_OBJECT + OBJECT + OPERATION + ")" + OBJECT));
    private static final Map<String, String> LOADER_CALLS = Map.of(
            "getInstance", "()Lnet/fabricmc/loader/api/FabricLoader;",
            "getGameDir", "()Ljava/nio/file/Path;",
            "getConfigDir", "()Ljava/nio/file/Path;",
            "isDevelopmentEnvironment", "()Z");
    private static final Remapper TYPES = new Remapper() {
        @Override
        public String map(String name) {
            if (name.equals(COMPONENT) || name.startsWith(COMPONENT + "$")) {
                return SUPPORT + name.substring(name.lastIndexOf('/') + 1);
            }
            return switch (name) {
                case DRAW_ACCESSOR -> DRAW_INVOKER;
                case CONFIG + "$BuilderConsumer" -> "java/util/function/Consumer";
                default -> name;
            };
        }
    };

    static Map<String, byte[]> changes(JarFile jar, OwoLinks links, String id, Set<String> missing) throws IOException {
        byte[] metadata = TricksterJarPatchService.entry(jar, "fabric.mod.json");
        var changes = new HashMap<String, byte[]>();
        Set<String> entries = new HashSet<>();
        Set<String> applied = new HashSet<>();
        boolean trickster = id.equals("trickster");
        for (var iterator = jar.entries(); iterator.hasMoreElements();) {
            var entry = iterator.nextElement();
            String name = entry.getName();
            if (!entries.add(name) && !entry.isDirectory()) throw new IOException("Duplicate JAR entry " + name);
            if (!name.endsWith(".class")) continue;
            byte[] bytes = TricksterJarPatchService.entry(jar, entry);
            byte[] patched = patchClass(bytes, trickster, applied, missing);
            links.validate(patched, !trickster);
            if (patched != bytes) changes.put(name, patched);
        }
        if (trickster) {
            if (missing != null && !entries.contains(MIXIN_CLASS + ".class")) missing.add("Missing " + MIXIN_CLASS);
            expect(applied, missing, MANA_STORAGE + "#createStorages");
        } else {
            expect(applied, missing, HTML_EXPORTER + "#init");
            expect(applied, missing, WEB_IMAGE_RENDERER + "#writeImage");
        }
        JsonObject json = TricksterJarPatchService.json(metadata);
        if (!id.equals(json.get("id").getAsString())) throw new IOException("Unexpected id in fabric.mod.json");
        if (patchMetadata(json, jar, changes, trickster)) {
            changes.put("fabric.mod.json", json.toString().getBytes(StandardCharsets.UTF_8));
        }
        if (entries.contains(TricksterJarPatchService.LEGACY_MARKER)) {
            changes.put(TricksterJarPatchService.LEGACY_MARKER, null);
        }
        return changes;
    }

    /** Anchors are only reported for an unpatched source jar; a patched one no longer contains them. */
    private static void expect(Set<String> applied, Set<String> missing, String anchor) {
        if (missing != null && !applied.contains(anchor)) missing.add("Unmatched patch anchor " + anchor);
    }

    private static boolean patchMetadata(JsonObject json, JarFile jar, Map<String, byte[]> changes,
                                         boolean trickster) throws IOException {
        JsonObject dependencies = json.getAsJsonObject("depends");
        if (dependencies == null || !dependencies.has("owo") || !dependencies.has("fabricloader")) {
            throw new IOException("Missing owo or fabricloader dependency in fabric.mod.json");
        }
        boolean changed = set(dependencies, "owo", "*") | set(dependencies, "cmi_braid_compat", "*");
        if (!trickster) changed |= set(dependencies, "fabricloader", ">=0.19.0");
        JsonArray nested = json.getAsJsonArray("jars");
        Set<String> sentinels = new HashSet<>();
        if (nested != null) {
            for (JsonElement item : nested.asList().stream().toList()) {
                String path = item.getAsJsonObject().get("file").getAsString();
                if (!nestedId(jar, path).equals("owo-sentinel")) continue;
                if (!sentinels.add(path)) throw new IOException("Duplicate sentinel declaration " + path);
                changes.put(path, null);
                nested.remove(item);
                changed = true;
            }
        }
        for (var iterator = jar.entries(); iterator.hasMoreElements();) {
            String name = iterator.nextElement().getName();
            if (name.endsWith(".jar") && name.contains("/owo-sentinel-") && !sentinels.contains(name)) {
                throw new IOException("Undeclared or unexpected sentinel " + name);
            }
        }
        return changed;
    }

    private static String nestedId(JarFile jar, String path) throws IOException {
        var entry = jar.getJarEntry(path);
        if (entry == null) throw new IOException("Missing nested " + path + " from fabric.mod.json");
        try (var stream = new ZipInputStream(jar.getInputStream(entry))) {
            for (var next = stream.getNextEntry(); next != null; next = stream.getNextEntry()) {
                if (next.getName().equals("fabric.mod.json")) {
                    return TricksterJarPatchService.json(stream.readAllBytes()).get("id").getAsString();
                }
            }
        }
        return "";
    }

    private static boolean set(JsonObject json, String key, String value) {
        if (json.has(key) && json.get(key).isJsonPrimitive() && value.equals(json.get(key).getAsString())) return false;
        json.addProperty(key, value);
        return true;
    }

    private static byte[] patchClass(byte[] bytes, boolean trickster, Set<String> applied, Set<String> missing)
            throws IOException {
        ClassReader reader = new ClassReader(bytes);
        ClassNode node = new ClassNode();
        reader.accept(node, 0);
        boolean changed = trickster && node.name.equals(MIXIN_CLASS) && patchKeys(node);
        if (trickster) checkTricksterMixins(node, missing);
        for (MethodNode method : node.methods) {
            for (var instruction : method.instructions) {
                if (!(instruction instanceof MethodInsnNode call)) continue;
                if (trickster && node.name.equals(MANA_STORAGE)
                        && method.name.equals("createStorages")
                        && call.owner.equals("io/wispforest/accessories/api/AccessoriesCapability")
                        && call.name.equals("getAllEquipped") && call.desc.equals("()Ljava/util/List;")
                        && call.getOpcode() == Opcodes.INVOKEINTERFACE) {
                    call.setOpcode(Opcodes.INVOKESTATIC);
                    call.itf = false;
                    call.owner = SUPPORT + "AccessoryManaBridge";
                    call.name = "getEquipped";
                    call.desc = "(Lio/wispforest/accessories/api/AccessoriesCapability;)Ljava/util/List;";
                    applied.add(MANA_STORAGE + "#createStorages");
                    changed = true;
                }
                if (node.name.equals(HTML_EXPORTER) && method.name.equals("init")
                        && call.owner.equals("net/minecraft/class_525")
                        && call.name.equals("method_31130")
                        && call.desc.equals("(Lnet/minecraft/class_310;Lnet/minecraft/class_437;)V")
                        && call.getOpcode() == Opcodes.INVOKESTATIC) {
                    call.owner = SUPPORT + "FeyflowerExport";
                    call.name = "openWorld";
                    applied.add(HTML_EXPORTER + "#init");
                    changed = true;
                }
                if (node.name.equals(WEB_IMAGE_RENDERER) && method.name.equals("writeImage")
                        && call.owner.equals("net/minecraft/class_1011") && call.name.equals("method_4314")
                        && call.desc.equals("(Ljava/nio/file/Path;)V") && call.getOpcode() == Opcodes.INVOKEVIRTUAL) {
                    // Entries in subdirectories produce nested image paths.
                    call.setOpcode(Opcodes.INVOKESTATIC);
                    call.owner = SUPPORT + "FeyflowerExport";
                    call.name = "writeImage";
                    call.desc = "(Lnet/minecraft/class_1011;Ljava/nio/file/Path;)V";
                    applied.add(WEB_IMAGE_RENDERER + "#writeImage");
                    changed = true;
                }
                if (call.owner.equals(SOUNDS) && call.name.equals("play")) {
                    if (call.getOpcode() != Opcodes.INVOKESTATIC || !call.desc.equals("(Lnet/minecraft/class_3414;)V")) {
                        throw new IOException(node.name + '#' + method.name + " unexpected UISounds.play" + call.desc);
                    }
                    call.owner = SUPPORT + "BraidSounds";
                    changed = true;
                }
            }
        }
        ClassWriter writer = new ClassWriter(0);
        var remapper = new Remapper() {
            boolean renamed;

            @Override
            public String map(String name) {
                String mapped = TYPES.map(name);
                renamed |= !mapped.equals(name);
                return mapped;
            }
        };
        node.accept(new ClassRemapper(writer, remapper));
        return changed || remapper.renamed ? writer.toByteArray() : bytes;
    }

    private static void checkTricksterMixins(ClassNode node, Set<String> missing) {
        if (missing == null) return;
        if (node.name.equals(COMPONENT_ACCESSOR)) {
            var mixin = annotation(node.invisibleAnnotations, "Lorg/spongepowered/asm/mixin/Mixin;");
            Object targets = value(mixin, "value");
            boolean correctTarget = List.of(Type.getObjectType(COMPONENT)).equals(targets)
                    || List.of(Type.getObjectType(TYPES.map(COMPONENT))).equals(targets);
            boolean correctField = node.methods.stream().anyMatch(method ->
                    method.desc.equals("()Lio/wispforest/owo/braid/core/EventBinding;")
                            && "eventBinding".equals(value(annotation(method.visibleAnnotations,
                            "Lorg/spongepowered/asm/mixin/gen/Accessor;"), "value")));
            if (!correctTarget || !correctField) missing.add("Unexpected BraidComponent accessor in " + node.name);
        } else if (node.name.equals(WORLD_MIXIN)) {
            for (var method : node.methods) {
                if (!method.name.equals("worldPinTick")) continue;
                var injection = annotation(method.visibleAnnotations, "Lorg/spongepowered/asm/mixin/injection/Inject;");
                if (List.of("method_39998").equals(value(injection, "method"))) {
                    missing.add(node.name + "#worldPinTick selects both NeoForge overloads of method_39998");
                }
            }
        }
    }

    static boolean supportsLoaderCall(String name, String descriptor) {
        return descriptor.equals(LOADER_CALLS.get(name));
    }

    private static boolean patchKeys(ClassNode node) throws IOException {
        var injection = annotation(node.invisibleAnnotations, "Lorg/spongepowered/asm/mixin/Mixin;");
        if (!List.of(Type.getType("Lnet/minecraft/class_304;")).equals(value(injection, "value"))
                || node.methods.stream().noneMatch(m -> m.name.equals("getContextKeyBinding")
                        && m.desc.equals("(" + KEY + ")Lnet/minecraft/class_304;")
                        && (m.access & Opcodes.ACC_STATIC) != 0)) {
            throw new IOException("Unexpected target or contextual binding helper in " + MIXIN_CLASS);
        }
        boolean changed = false;
        ClassNode template = readPatchTemplate();
        for (KeyRule rule : KEYS) {
            var matches = node.methods.stream().filter(m -> m.name.equals(rule.handler())).toList();
            if (matches.size() != 1) throw unexpected(rule);
            MethodNode method = matches.getFirst();
            MethodNode replacement = template.methods.stream().filter(m -> m.name.equals(rule.handler())).findFirst()
                    .orElseThrow(() -> unexpected(rule));
            if ((method.access & (Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC)) != (Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC)) {
                throw unexpected(rule);
            }
            if (sameInjection(method, replacement, false) && method.desc.equals(replacement.desc)) continue;
            if (sameInjection(method, replacement, true)
                    && method.desc.equals(replacement.desc.replace(")Ljava/util/List;", ")Ljava/util/Collection;"))) {
                node.methods.set(node.methods.indexOf(method), replacement);
                changed = true;
                continue;
            }
            var wrap = annotation(method.visibleAnnotations, WRAP);
            Object points = value(wrap, "at");
            if (!method.desc.equals(rule.descriptor()) || !List.of(rule.method()).equals(value(wrap, "method"))
                    || !(points instanceof List<?> list) || list.size() != 1
                    || !(list.getFirst() instanceof AnnotationNode at)
                    || !"INVOKE".equals(value(at, "value")) || !rule.target().equals(value(at, "target"))) {
                throw unexpected(rule);
            }
            node.methods.set(node.methods.indexOf(method), replacement);
            changed = true;
        }
        return changed;
    }

    private static boolean sameInjection(MethodNode method, MethodNode replacement, boolean legacyCollection) {
        // Old installations already contain the native template. Match the
        // selector and target as well as the handler ABI independently of markers.
        var actual = annotation(method.visibleAnnotations, WRAP);
        var expected = annotation(replacement.visibleAnnotations, WRAP);
        if (!java.util.Objects.equals(value(actual, "method"), value(expected, "method"))
                || !Boolean.FALSE.equals(value(actual, "remap"))
                || !Integer.valueOf(0).equals(value(actual, "require"))) return false;
        var actualPoints = value(actual, "at");
        var expectedPoints = value(expected, "at");
        return actualPoints instanceof List<?> a && expectedPoints instanceof List<?> e
                && a.size() == 1 && e.size() == 1
                && a.getFirst() instanceof AnnotationNode aa && e.getFirst() instanceof AnnotationNode ee
                && "INVOKE".equals(value(aa, "value")) && Boolean.FALSE.equals(value(aa, "remap"))
                && java.util.Objects.equals(value(aa, "target"),
                    legacyCollection && value(ee, "target") instanceof String target
                            ? target.replace(")Ljava/util/List;", ")Ljava/util/Collection;") : value(ee, "target"));
    }

    private static IOException unexpected(KeyRule rule) {
        return new IOException("Unexpected injection at " + MIXIN_CLASS + "#" + rule.handler() + rule.descriptor());
    }

    private static AnnotationNode annotation(List<AnnotationNode> annotations, String descriptor) {
        if (annotations == null) return null;
        return annotations.stream().filter(a -> a.desc.equals(descriptor)).findFirst().orElse(null);
    }

    private static Object value(AnnotationNode annotation, String key) {
        if (annotation != null && annotation.values != null) {
            for (int i = 0; i < annotation.values.size(); i += 2) {
                if (key.equals(annotation.values.get(i))) return annotation.values.get(i + 1);
            }
        }
        return null;
    }

    private record KeyRule(String handler, String method, String target, String descriptor) {
    }
    private static ClassNode readPatchTemplate() throws IOException {
        ClassNode template = new ClassNode(Opcodes.ASM9);
        try (InputStream input = UpstreamOwoPatch.class.getResourceAsStream("/" + TEMPLATE_CLASS + ".class")) {
            if (input == null) {
                throw new IOException("Missing keybinding patch template");
            }
            // The source jar is intermediary mapped. Connector subsequently maps
            // these descriptors and setDown calls along with Trickster's helper.
            new ClassReader(input).accept(new ClassRemapper(template, new Remapper() {
                @Override
                public String map(String name) {
                    return switch (name) {
                        case TEMPLATE_CLASS -> MIXIN_CLASS;
                        case "net/minecraft/client/KeyMapping" -> "net/minecraft/class_304";
                        case "com/mojang/blaze3d/platform/InputConstants$Key" -> "net/minecraft/class_3675$class_306";
                        default -> name;
                    };
                }

                @Override
                public String mapMethodName(String owner, String name, String descriptor) {
                    return owner.equals("net/minecraft/client/KeyMapping") && name.equals("setDown")
                            && descriptor.equals("(Z)V") ? "method_23481" : name;
                }
            }), 0);
        }
        return template;
    }


}
