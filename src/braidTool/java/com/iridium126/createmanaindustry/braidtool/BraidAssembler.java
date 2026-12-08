package com.iridium126.createmanaindustry.braidtool;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.ClassNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Extracts the Mojang-mapped Braid implementation produced by Loom for the native mod. */
public final class BraidAssembler {
    private static final String OWO = "io/wispforest/owo/";
    private static final String BRAID = OWO + "braid/";
    private static final String MIXIN = OWO + "mixin/";
    private static final String NATIVE = "com/iridium126/createmanaindustry/braid/";
    private static final String DRAW = OWO + "mixin/ui/access/DrawContextAccessor";
    private static final String SOUNDS = OWO + "ui/util/UISounds";
    private static final String COMPONENT = OWO + "ui/component/BraidComponent";
    private static final Set<String> MIXINS = Set.of(
            "braid/Matrix3x2fStackAccessor", "braid/ScreenMixin",
            "braid/TextureUtilMixin", "braid/ToastManagerMixin",
            "ui/display/GameRendererMixin", "ui/display/InGameHudMixin",
            "ui/display/MinecraftClientMixin", "ui/display/MouseMixin", "ui/layers/MouseMixin",
            "ui/access/AbstractTextureAccessor", "ui/access/RenderSystemAccessor");
    private static final Map<String, String> MOVED = Map.of(
            OWO + "util/pond/OwoScreenExtension", NATIVE + "BraidScreenExtension",
            DRAW, OWO + "mixin/ui/DrawContextInvoker",
            OWO + "ui/util/ScissorStack", NATIVE + "BraidScissorStack",
            OWO + "util/FramebufferOverride", NATIVE + "FramebufferOverride",
            OWO + "util/ViewerStack", NATIVE + "ViewerStack");
    private static final Pattern INTERMEDIARY = Pattern.compile("net/minecraft/class_\\d+(?:\\$class_\\d+)*");

    private BraidAssembler() {
    }

    public static void main(String[] args) throws IOException {
        Path output = Path.of(args[3]);
        if (Files.isDirectory(output)) {
            // Replace only this task's generated extraction, including entries
            // removed from an updated upstream library.
            try (var generated = Files.walk(output)) {
                for (var path : generated.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
        try (var fabric = new JarFile(args[0]); var owo = new JarFile(args[1]); var connector = new JarFile(args[2]);
             var game = new JarFile(args[4])) {
            var names = new Names(connector);
            var mixins = new JsonArray();
            mixins.add("WindowFrameMixin");
            mixins.add("FeyflowerExportRewardsMixin");
            var shadow = new HashMap<String, String>();
            var minecraft = new HashMap<String, ClassNode>();
            var refmap = new JsonObject();
            var originalRefs = JsonParser.parseString(new String(read(fabric, "owo-lib-refmap.json"), StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonObject("mappings");
            for (String mixin : MIXINS.stream().sorted().toList()) {
                String original = MIXIN + mixin;
                var refs = originalRefs.getAsJsonObject(original);
                mixins.add(mixin.replace('/', '.'));
                var node = new ClassNode();
                new ClassReader(read(fabric, original + ".class")).accept(node, ClassReader.SKIP_CODE);
                if (node.invisibleAnnotations == null) continue;
                for (var annotation : node.invisibleAnnotations) {
                    if (!annotation.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;") || annotation.values == null) continue;
                    int at = annotation.values.indexOf("value");
                    if (at < 0) continue;
                    var targets = (List<?>) annotation.values.get(at + 1);
                    if (targets.size() == 1 && targets.getFirst() instanceof Type target) {
                        if (refs != null) {
                            var converted = new JsonObject();
                            for (var entry : refs.entrySet()) {
                                String selector = names.selector(entry.getValue().getAsString());
                                checkGameReference(game, minecraft, target.getInternalName(), selector, original);
                                converted.addProperty(entry.getKey(), selector);
                            }
                            refmap.add(move(original), converted);
                        }
                        String intermediary = names.reverseClasses.get(target.getInternalName());
                        if (intermediary == null) continue;
                        for (var field : node.fields) {
                            String mapped = names.fieldNames.get(intermediary + "." + field.name);
                            if (mapped != null) shadow.put(original + "." + field.name, mapped);
                        }
                    }
                }
            }

            var move = new Remapper() {
                @Override
                public String map(String name) {
                    return BraidAssembler.move(name);
                }

                @Override
                public String mapFieldName(String owner, String name, String descriptor) {
                    return shadow.getOrDefault(owner + "." + name, name);
                }
            };
            Set<String> officialPackages = owo.stream().map(e -> e.getName()).filter(s -> s.endsWith(".class"))
                    .map(BraidAssembler::packageName).collect(Collectors.toSet());
            Set<String> extracted = new HashSet<>();
            for (var entries = fabric.entries(); entries.hasMoreElements();) {
                var item = entries.nextElement();
                String path = item.getName();
                if (item.isDirectory()) continue;
                if (path.endsWith(".class") && selected(path.substring(0, path.length() - 6))) {
                    byte[] bytes = extract(read(fabric, path), move);
                    String mapped = new ClassReader(bytes).getClassName();
                    if (officialPackages.contains(packageName(mapped))) {
                        throw new IOException("Braid and official owo both own Java package " + packageName(mapped));
                    }
                    write(output, mapped + ".class", bytes);
                    extracted.add(mapped);
                } else if (path.startsWith("assets/owo/") && (path.contains("/braid_") || path.contains("/sprites/cursors/"))) {
                    write(output, path, read(fabric, path));
                }
            }
            if (!extracted.contains(move(COMPONENT)) || !extracted.contains(BRAID + "core/AppState")
                    || !Files.isRegularFile(output.resolve("assets/owo/textures/gui/braid_logo.png"))) {
                throw new IOException("Braid extraction is missing the widget implementation or resources");
            }
            for (String name : MIXINS) {
                if (!extracted.contains(move(MIXIN + name))) throw new IOException("Missing Braid mixin " + name);
            }
            write(output, "LICENSE_owo-braid", read(fabric, "LICENSE_owo-lib"));
            var referenceMap = new JsonObject();
            referenceMap.add("mappings", refmap);
            write(output, "cmi_braid_compat.refmap.json", json(referenceMap));
            var config = new JsonObject();
            config.addProperty("required", true);
            config.addProperty("minVersion", "0.8");
            config.addProperty("compatibilityLevel", "JAVA_21");
            config.addProperty("package", NATIVE.replace('/', '.') + "mixin");
            config.addProperty("refmap", "cmi_braid_compat.refmap.json");
            config.add("client", mixins);
            var injectors = new JsonObject();
            injectors.addProperty("defaultRequire", 1);
            config.add("injectors", injectors);
            write(output, "cmi_braid_compat.mixins.json", json(config));
        }
    }

    private static void checkGameReference(JarFile game, Map<String, ClassNode> seen, String target,
                                           String selector, String mixin) throws IOException {
        String owner = target;
        String member = selector;
        if (selector.startsWith("L") && selector.contains(";")) {
            int split = selector.indexOf(';');
            owner = selector.substring(1, split);
            member = selector.substring(split + 1);
        }
        if (!owner.startsWith("net/minecraft/") && !owner.startsWith("com/mojang/blaze3d/")) return;
        if (!exists(game, seen, owner, member, new HashSet<>())) {
            throw new IOException(mixin + " refers to missing Minecraft target " + owner + "." + member);
        }
    }

    private static boolean exists(JarFile game, Map<String, ClassNode> seen, String owner, String member,
                                  Set<String> visiting) throws IOException {
        if (owner == null || !visiting.add(owner)) return false;
        ClassNode type = seen.get(owner);
        if (type == null) {
            if (game.getJarEntry(owner + ".class") == null) return false;
            type = new ClassNode();
            new ClassReader(read(game, owner + ".class")).accept(type, ClassReader.SKIP_CODE);
            seen.put(owner, type);
        }
        if (type.methods.stream().anyMatch(method -> member.equals(method.name + method.desc))
                || type.fields.stream().anyMatch(field -> member.equals(field.name + ":" + field.desc))) return true;
        if (exists(game, seen, type.superName, member, visiting)) return true;
        for (String parent : type.interfaces) {
            if (exists(game, seen, parent, member, visiting)) return true;
        }
        return false;
    }

    private static byte[] extract(byte[] source, Remapper move) throws IOException {
        var node = new ClassNode();
        new ClassReader(source).accept(node, ClassReader.SKIP_DEBUG);
        adaptClientEvents(node);
        for (var method : node.methods) {
            for (var instruction : method.instructions) {
                if (instruction instanceof MethodInsnNode call) {
                    if (call.owner.equals(SOUNDS) && call.name.equals("play")) call.owner = NATIVE + "BraidSounds";
                    if (call.owner.equals(OWO + "ui/util/NinePatchTexture") && call.name.equals("draw")
                            && call.desc.endsWith("L" + OWO + "ui/core/Color;)V")) call.owner = NATIVE + "BraidResources";
                    if (call.owner.equals(OWO + "Owo") && call.name.equals("id")) call.owner = NATIVE + "BraidResources";
                } else if (instruction instanceof FieldInsnNode field && field.owner.equals(OWO + "Owo")
                        && field.name.equals("LOGGER") && field.desc.equals("Lorg/slf4j/Logger;")) {
                    field.owner = NATIVE + "BraidResources";
                }
            }
        }
        var writer = new ClassWriter(0);
        node.accept(new ClassRemapper(writer, move));
        return writer.toByteArray();
    }

    private static void adaptClientEvents(ClassNode node) throws IOException {
        switch (node.name) {
            case BRAID + "util/layers/BraidLayersBinding" -> {
                removeRegistrations(node, method(node, "<clinit>", "()V"), "LAYERS", 1, "lambda$static$");
                expose(method(node, "setupLayers", "(Lnet/minecraft/client/gui/screens/Screen;)V"), "setupLayers");
            }
            case BRAID + "util/BraidHudBinding" -> {
                removeRegistrations(node, method(node, "<clinit>", "()V"), "ELEMENTS", 1, "");
                expose(method(node, "lambda$static$0", "(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/client/DeltaTracker;)V"),
                        "cmi$render");
            }
            case BRAID + "util/BraidHudElement" -> {
                MethodNode constructor = method(node, "<init>", "(L" + BRAID + "framework/widget/Widget;)V");
                removeRegistrations(node, constructor, "widget", 2, "lambda$new$");
                constructor.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
                constructor.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, NATIVE + "BraidClientEvents",
                        "registerHudElement", "(L" + node.name + ";)V", false));
                constructor.instructions.add(new InsnNode(Opcodes.RETURN));
                expose(method(node, "setupAppState", "()V"), "setupAppState");
                expose(method(node, "resetAppState", "()V"), "resetAppState");
            }
            case BRAID + "core/BraidWindowScheduler" -> {
                removeRegistrations(node, method(node, "<clinit>", "()V"), "APPS", 2, "");
                expose(method(node, "frame", "()V"), "cmi$frame");
                expose(method(node, "lambda$static$2", "(Lnet/minecraft/client/Minecraft;)V"), "cmi$shutdown");
                node.methods.remove(method(node, "lambda$static$0", "(Lnet/minecraft/client/Minecraft;)V"));
            }
            case BRAID + "display/BraidDisplayBinding" -> {
                removeRegistrations(node, method(node, "<clinit>", "()V"), "ACTIVE_DISPLAYS", 1, "lambda$static$");
                var displays = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "cmi$displays", "()Ljava/util/List;",
                        "()Ljava/util/List<L" + BRAID + "display/BraidDisplay;>;", null);
                displays.instructions.add(new FieldInsnNode(Opcodes.GETSTATIC, node.name, "ACTIVE_DISPLAYS", "Ljava/util/List;"));
                displays.instructions.add(new InsnNode(Opcodes.ARETURN));
                displays.maxStack = 1;
                node.methods.add(displays);
            }
            case BRAID + "display/BraidDisplay" -> {
                var field = node.fields.stream().filter(f -> f.name.equals("renderAutomatically") && f.desc.equals("Z"))
                        .findFirst().orElseThrow(() -> new IOException(node.name + " missing renderAutomatically"));
                field.access = (field.access & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED)) | Opcodes.ACC_PUBLIC;
            }
            case MIXIN + "ui/layers/MouseMixin" -> node.methods.remove(method(node, "captureScreenMouseDrag",
                    "(Lnet/minecraft/client/gui/screens/Screen;DDDDLorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V"));
            default -> {
            }
        }
    }

    private static void removeRegistrations(ClassNode owner, MethodNode method, String initializedField, int count,
                                            String removeLambdaPrefix) throws IOException {
        var anchors = java.util.Arrays.stream(method.instructions.toArray())
                .filter(i -> i instanceof FieldInsnNode field && field.owner.equals(owner.name)
                        && field.name.equals(initializedField)
                        && (field.getOpcode() == Opcodes.PUTSTATIC || field.getOpcode() == Opcodes.PUTFIELD)).toList();
        if (anchors.size() != 1 || !method.tryCatchBlocks.isEmpty()) {
            throw new IOException(owner.name + "#" + method.name + " unexpected initialization of " + initializedField);
        }
        int calls = 0;
        for (var i = anchors.getFirst().getNext(); i != null; i = i.getNext()) {
            if (i instanceof MethodInsnNode call && call.owner.equals("net/fabricmc/fabric/api/event/Event")
                    && call.name.equals("register")) calls++;
        }
        if (calls != count) throw new IOException(owner.name + " unexpected number of Fabric event registrations: " + calls);
        while (anchors.getFirst().getNext() != null) method.instructions.remove(anchors.getFirst().getNext());
        if (!method.name.equals("<init>")) method.instructions.add(new InsnNode(Opcodes.RETURN));
        if (!removeLambdaPrefix.isEmpty()) owner.methods.removeIf(m -> m.name.startsWith(removeLambdaPrefix));
    }

    private static MethodNode method(ClassNode node, String name, String descriptor) throws IOException {
        var matches = node.methods.stream().filter(m -> m.name.equals(name) && m.desc.equals(descriptor)).toList();
        if (matches.size() != 1) throw new IOException(node.name + " expected one " + name + descriptor);
        return matches.getFirst();
    }

    private static void expose(MethodNode method, String name) {
        method.name = name;
        method.access = (method.access & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED | Opcodes.ACC_SYNTHETIC)) | Opcodes.ACC_PUBLIC;
    }

    private static boolean selected(String type) {
        return type.startsWith(BRAID) || type.equals(COMPONENT) || type.startsWith(COMPONENT + "$")
                || MOVED.keySet().stream().anyMatch(n -> !n.equals(DRAW) && (type.equals(n) || type.startsWith(n + "$")))
                || type.startsWith(MIXIN) && MIXINS.contains(type.substring(MIXIN.length()));
    }

    private static String move(String type) {
        if (type.equals(COMPONENT) || type.startsWith(COMPONENT + "$")) {
            return NATIVE + type.substring(type.lastIndexOf('/') + 1);
        }
        if (type.startsWith(MIXIN) && MIXINS.contains(type.substring(MIXIN.length()))) {
            return NATIVE + "mixin/" + type.substring(MIXIN.length());
        }
        int nested = type.indexOf('$');
        if (nested >= 0) {
            String outer = type.substring(0, nested);
            return MOVED.getOrDefault(outer, outer) + type.substring(nested);
        }
        return MOVED.getOrDefault(type, type);
    }

    private static byte[] read(JarFile jar, String path) throws IOException {
        var entry = jar.getJarEntry(path);
        if (entry == null) throw new IOException(jar.getName() + " is missing " + path);
        try (var in = jar.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }

    private static void write(Path directory, String path, byte[] bytes) throws IOException {
        Path output = directory.resolve(path);
        Files.createDirectories(output.getParent());
        Files.write(output, bytes);
    }

    private static String packageName(String path) {
        int separator = path.lastIndexOf('/');
        return separator < 0 ? "" : path.substring(0, separator);
    }

    private static byte[] json(JsonObject value) {
        return value.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static final class Names {
        final Map<String, String> classes = new HashMap<>();
        final Map<String, String> reverseClasses = new HashMap<>();
        final Map<String, String> officialToIntermediary = new HashMap<>();
        final Map<String, String> methodNames = new HashMap<>();
        final Map<String, String> fieldNames = new HashMap<>();
        final Map<String, String> inheritedMethods = new HashMap<>();
        final Map<String, String> inheritedFields = new HashMap<>();

        Names(JarFile connector) throws IOException {
            var entry = connector.getJarEntry("mappings/mappings.tiny");
            if (entry == null) throw new IOException("Connector is missing Minecraft mappings");
            var rows = new java.util.ArrayList<String[]>();
            try (var reader = new BufferedReader(new InputStreamReader(connector.getInputStream(entry), StandardCharsets.UTF_8))) {
                if (!"v1\tofficial\tintermediary\tmojang".equals(reader.readLine())) {
                    throw new IOException("Unexpected Connector mappings format");
                }
                for (String row; (row = reader.readLine()) != null;) {
                    String[] fields = row.split("\t");
                    if (fields[0].equals("CLASS")) {
                        officialToIntermediary.put(fields[1], fields[2]);
                        classes.put(fields[2], fields[3]);
                        reverseClasses.put(fields[3], fields[2]);
                    } else {
                        rows.add(fields);
                    }
                }
            }
            var descriptors = new Remapper() {
                @Override
                public String map(String type) {
                    return officialToIntermediary.getOrDefault(type, type);
                }
            };
            for (String[] row : rows) {
                String owner = officialToIntermediary.get(row[1]);
                if (row[0].equals("METHOD")) {
                    String signature = row[4] + descriptors.mapMethodDesc(row[2]);
                    methodNames.put(owner + "." + signature, row[5]);
                    inheritedMethods.merge(signature, row[5], Names::sameName);
                } else if (row[0].equals("FIELD")) {
                    fieldNames.put(owner + "." + row[4], row[5]);
                    inheritedFields.merge(row[4], row[5], Names::sameName);
                }
            }
        }

        private static String sameName(String first, String second) {
            return first.equals(second) ? first : "";
        }

        String selector(String selector) {
            String owner = "";
            String member = selector;
            if (selector.startsWith("L") && selector.contains(";")) {
                int semicolon = selector.indexOf(';');
                owner = selector.substring(1, semicolon);
                member = selector.substring(semicolon + 1);
            }
            String result = member;
            int type = member.indexOf('(');
            if (type >= 0) {
                String name = methodNames.getOrDefault(owner + "." + member, inheritedMethods.get(member));
                result = (name == null || name.isEmpty() ? member.substring(0, type) : name) + member.substring(type);
            } else {
                type = member.indexOf(':');
                if (type >= 0) {
                    String key = member.substring(0, type);
                    String name = fieldNames.getOrDefault(owner + "." + key, inheritedFields.get(key));
                    result = (name == null || name.isEmpty() ? key : name) + member.substring(type);
                }
            }
            String combined = owner.isEmpty() ? result : "L" + owner + ";" + result;
            return INTERMEDIARY.matcher(combined).replaceAll(match ->
                    java.util.regex.Matcher.quoteReplacement(classes.getOrDefault(match.group(), match.group())));
        }
    }
}
