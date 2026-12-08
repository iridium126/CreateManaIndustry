package com.iridium126.createmanaindustry.bootstrap;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarFile;
import java.util.zip.ZipInputStream;

final class OwoLinks {
    private static final String MINECRAFT_TYPE = "Lnet/minecraft/*;";
    private final Map<String, ClassNode> classes = new HashMap<>();
    private final Map<String, String> canonicalDescriptors = new HashMap<>();
    private final Set<String> unresolved = new TreeSet<>();

    static OwoLinks load(Path owo, InputStream braid) throws IOException {
        var links = new OwoLinks();
        try (var jar = new JarFile(owo.toFile(), false)) {
            for (var entries = jar.entries(); entries.hasMoreElements();) {
                var entry = entries.nextElement();
                String name = entry.getName();
                if (name.endsWith(".class")) {
                    links.index(TricksterJarPatchService.entry(jar, entry));
                } else if (name.startsWith("META-INF/jars/") && name.endsWith(".jar")) {
                    links.indexJar(jar.getInputStream(entry), null);
                }
            }
        }
        var braidClasses = new ArrayList<byte[]>();
        Set<String> owoPackages = links.classes.keySet().stream()
                .map(OwoLinks::packageName).collect(java.util.stream.Collectors.toSet());
        links.indexJar(braid, braidClasses);
        Set<String> shared = new TreeSet<>();
        for (byte[] bytes : braidClasses) {
            String name = new ClassReader(bytes).getClassName();
            if (owoPackages.contains(packageName(name))) {
                shared.add(packageName(name));
            }
            links.validate(bytes, false);
        }
        if (!shared.isEmpty()) {
            throw new IOException("Braid and installed owo share Java package " + String.join(", ", shared));
        }
        return links;
    }

    private void indexJar(InputStream source, List<byte[]> validate) throws IOException {
        try (var in = new ZipInputStream(source)) {
            for (var entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                if (entry.getName().endsWith(".class") && !entry.getName().startsWith("META-INF/")) {
                    byte[] bytes = in.readAllBytes();
                    index(bytes);
                    if (validate != null) validate.add(bytes);
                }
            }
        }
    }

    private void index(byte[] bytes) throws IOException {
        var type = new ClassNode();
        new ClassReader(bytes).accept(type, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (classes.putIfAbsent(type.name, type) != null && checkedType(type.name)) {
            throw new IOException("Duplicate dependency class " + type.name);
        }
    }

    /** Collects what the patched jar cannot resolve against the installed owo instead of rejecting it. */
    void validate(byte[] bytes, boolean checkLoader) {
        var type = new ClassNode();
        Set<String> references = new HashSet<>();
        var names = new Remapper() {
            @Override
            public String map(String name) {
                if (checkedType(name)) references.add(name);
                return name;
            }
        };
        new ClassReader(bytes).accept(new ClassRemapper(type, names), ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        for (String dependency : references) {
            if (!classes.containsKey(dependency)) unresolved.add(type.name + " requires class " + dependency);
        }

        for (var method : type.methods) {
            String location = type.name + "#" + method.name + method.desc;
            for (var instruction : method.instructions) {
                if (instruction instanceof MethodInsnNode call) {
                    requireMember(location, call.owner, call.name, call.desc, false,
                            call.getOpcode() == Opcodes.INVOKESTATIC, checkLoader);
                } else if (instruction instanceof FieldInsnNode field) {
                    requireMember(location, field.owner, field.name, field.desc, true,
                            field.getOpcode() == Opcodes.GETSTATIC || field.getOpcode() == Opcodes.PUTSTATIC, false);
                } else if (instruction instanceof InvokeDynamicInsnNode indy) {
                    requireHandle(location, indy.bsm, checkLoader);
                    for (var argument : indy.bsmArgs) {
                        if (argument instanceof Handle handle) requireHandle(location, handle, checkLoader);
                    }
                } else if (instruction instanceof LdcInsnNode ldc && ldc.cst instanceof Handle handle) {
                    requireHandle(location, handle, checkLoader);
                }
            }
        }
    }

    Set<String> unresolved() {
        return unresolved;
    }

    private void requireHandle(String location, Handle handle, boolean loader) {
        int tag = handle.getTag();
        requireMember(location, handle.getOwner(), handle.getName(), handle.getDesc(), tag <= Opcodes.H_PUTSTATIC,
                tag == Opcodes.H_GETSTATIC || tag == Opcodes.H_PUTSTATIC || tag == Opcodes.H_INVOKESTATIC, loader);
    }

    private void requireMember(String location, String owner, String name, String descriptor,
                               boolean field, boolean isStatic, boolean loader) {
        if (loader && owner.startsWith("net/fabricmc/loader/")) {
            if (!owner.equals("net/fabricmc/loader/api/FabricLoader") || field
                    || !UpstreamOwoPatch.supportsLoaderCall(name, descriptor)) {
                unresolved.add(location + " uses an unchecked Fabric Loader API " + owner + "." + name + descriptor);
            }
        }
        if (!checkedType(owner)) return;
        if (!hasMember(classes.get(owner), name, descriptor, field, isStatic, new HashSet<>())) {
            unresolved.add(location + " requires " + owner + "." + name + descriptor);
        }
    }

    private boolean hasMember(ClassNode owner, String name, String descriptor, boolean field,
                              boolean isStatic, Set<String> visited) {
        if (owner == null || !visited.add(owner.name)) return false;
        int staticAccess = isStatic ? Opcodes.ACC_STATIC : 0;
        String expected = canonical(descriptor);
        if (field ? owner.fields.stream().anyMatch(f -> f.name.equals(name) && canonical(f.desc).equals(expected)
                        && (f.access & Opcodes.ACC_STATIC) == staticAccess)
                : owner.methods.stream().anyMatch(m -> m.name.equals(name) && canonical(m.desc).equals(expected)
                        && (m.access & Opcodes.ACC_STATIC) == staticAccess)) return true;
        if (name.equals("<init>")) return false;
        // Minecraft parents are verified by ModDev/Mixin. Their declarations are
        // intentionally absent from the bootstrap module, including on servers.
        if (isMinecraft(owner.superName) || owner.interfaces.stream().anyMatch(OwoLinks::isMinecraft)) return true;
        String parent = owner.superName;
        return hasMember(find(parent), name, descriptor, field, isStatic, visited)
                || owner.interfaces.stream().anyMatch(iface -> hasMember(find(iface), name, descriptor,
                        field, isStatic, visited));
    }

    private String canonical(String descriptor) {
        return canonicalDescriptors.computeIfAbsent(descriptor, OwoLinks::collapseMinecraft);
    }

    /** Intermediary renames Minecraft types, including some under com/mojang, so only their presence compares. */
    private static String collapseMinecraft(String descriptor) {
        int index = nextMinecraftType(descriptor, 0);
        if (index < 0) return descriptor;
        var collapsed = new StringBuilder(descriptor.length());
        int from = 0;
        while (index >= 0) {
            int end = descriptor.indexOf(';', index);
            if (end < 0) break;
            collapsed.append(descriptor, from, index).append(MINECRAFT_TYPE);
            from = end;
            index = nextMinecraftType(descriptor, from);
        }
        return collapsed.append(descriptor, from, descriptor.length()).toString();
    }

    private static int nextMinecraftType(String descriptor, int from) {
        int minecraft = descriptor.indexOf("Lnet/minecraft/", from);
        int mojang = descriptor.indexOf("Lcom/mojang/", from);
        if (minecraft < 0) return mojang;
        if (mojang < 0) return minecraft;
        return Math.min(minecraft, mojang);
    }

    private ClassNode find(String owner) {
        if (owner == null || !owner.startsWith("java/")) return classes.get(owner);
        return classes.computeIfAbsent(owner, name -> {
            try (var in = ClassLoader.getSystemResourceAsStream(name + ".class")) {
                if (in == null) return null;
                var type = new ClassNode();
                new ClassReader(in).accept(type, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                return type;
            } catch (IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        });
    }

    private static boolean isMinecraft(String type) {
        return type != null && (type.startsWith("net/minecraft/") || type.startsWith("com/mojang/"));
    }

    private static String packageName(String name) {
        int separator = name.lastIndexOf('/');
        return separator < 0 ? "" : name.substring(0, separator);
    }

    private static boolean checkedType(String name) {
        return name.startsWith("io/wispforest/owo/") || name.startsWith("io/wispforest/endec/")
                || name.startsWith(UpstreamOwoPatch.SUPPORT);
    }
}
