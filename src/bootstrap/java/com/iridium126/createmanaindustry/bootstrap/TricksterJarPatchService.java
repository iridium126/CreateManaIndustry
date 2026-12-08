package com.iridium126.createmanaindustry.bootstrap;

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.toml.TomlParser;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import cpw.mods.modlauncher.api.IEnvironment;
import cpw.mods.modlauncher.api.ITransformationService;
import cpw.mods.modlauncher.api.ITransformer;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipException;

/** Adapts original Fabric jars before Connector reads their metadata or runs Adapter. */
public final class TricksterJarPatchService implements ITransformationService {
    static final String BRAID_RESOURCE = "/META-INF/jars/cmi_braid_compat.jar";
    static final String MARKER = "META-INF/cmi/owo-bridge.json";
    static final String LEGACY_MARKER = "META-INF/cmi/trickster-keybinding-patch.txt";
    private static final int REVISION = 1;
    private static final int DETAIL_LIMIT = 20;
    private static volatile boolean braidRequired;

    @Override
    public String name() {
        return "cmi_trickster_patch";
    }

    @Override
    public void initialize(IEnvironment environment) {
    }

    @Override
    public void onLoad(IEnvironment environment, Set<String> otherServices) {
        if (!otherServices.contains("connector_loader")) return;
        var gameDir = environment.getProperty(IEnvironment.Keys.GAMEDIR.get()).orElse(Path.of("."));
        try {
            braidRequired = patchMods(gameDir.resolve("mods"));
        } catch (IOException | RuntimeException exception) {
            warn("Compatibility check failed in " + gameDir, exception);
        }
    }

    @Override
    public List<? extends ITransformer<?>> transformers() {
        return List.of();
    }

    static boolean needsBraid() {
        return braidRequired;
    }

    static boolean patchMods(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) return false;
        try (var channel = FileChannel.open(directory.resolve(".patch.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            Map<String, List<ModJar>> candidates = new HashMap<>();
            try (var paths = Files.list(directory)) {
                for (Path path : paths.filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")).toList()) {
                    ModJar mod = identify(path);
                    if (mod != null) candidates.computeIfAbsent(mod.id(), ignored -> new ArrayList<>()).add(mod);
                }
            }
            if (!candidates.containsKey("trickster") && !candidates.containsKey("feyflower")) return false;
            ModJar trickster = single(candidates, "trickster");
            ModJar feyflower = single(candidates, "feyflower");
            // A patched jar requires the embedded Braid module, so Braid stays required even
            // when the other upstream jar can no longer be patched.
            boolean patched = (trickster != null && trickster.patched()) || (feyflower != null && feyflower.patched());
            if (trickster == null || feyflower == null) return patched;
            ModJar owo = single(candidates, "owo");
            if (owo == null) return patched;
            if (!owo.nativeMod()) {
                warn("Install a single NeoForge owo provider: " + owo.path(), null);
                return patched;
            }
            if (candidates.containsKey("cmi_braid_compat")) {
                warn("Braid is already installed separately: " + candidates.get("cmi_braid_compat"), null);
                return false;
            }
            var braid = TricksterJarPatchService.class.getResourceAsStream(BRAID_RESOURCE);
            if (braid == null) {
                warn("CMI is missing " + BRAID_RESOURCE, null);
                return patched;
            }
            try (braid) {
                var links = OwoLinks.load(owo.path(), braid);
                boolean tricksterReady = patchIndependently(trickster, links);
                boolean feyflowerReady = patchIndependently(feyflower, links);
                if (!links.unresolved().isEmpty()) {
                    warn("Unresolved links against the installed owo: " + summarize(links.unresolved()), null);
                }
                return patched || tricksterReady || feyflowerReady;
            }
        }
    }

    private static ModJar single(Map<String, List<ModJar>> candidates, String id) {
        var matches = candidates.getOrDefault(id, List.of());
        if (matches.size() == 1) return matches.getFirst();
        warn("Expected one " + id + " in mods, found " + matches.stream().map(ModJar::path).toList(), null);
        return null;
    }

    private static ModJar identify(Path path) throws IOException {
        try (var jar = new JarFile(path.toFile(), false)) {
            boolean patched = jar.getJarEntry(MARKER) != null;
            var toml = jar.getJarEntry("META-INF/neoforge.mods.toml");
            if (toml != null) {
                try (var reader = new InputStreamReader(jar.getInputStream(toml), StandardCharsets.UTF_8)) {
                    List<Config> mods = new TomlParser().parse(reader).getOrElse("mods", List.of());
                    for (Config mod : mods) {
                        String id = mod.get("modId");
                        if ("owo".equals(id) || "cmi_braid_compat".equals(id)) {
                            return new ModJar(path, id, mod.get("version"), true, patched);
                        }
                    }
                }
            }
            byte[] fabric = entry(jar, "fabric.mod.json");
            if (fabric != null) {
                var json = json(fabric);
                String id = json.get("id").getAsString();
                if (Set.of("trickster", "feyflower", "owo", "owo-sentinel").contains(id)) {
                    return new ModJar(path, id.equals("owo-sentinel") ? "owo" : id,
                            json.get("version").getAsString(), false, patched);
                }
            }
        } catch (ZipException | RuntimeException exception) {
            // FML reports malformed candidates during discovery.
        }
        return null;
    }

    private static boolean patchIndependently(ModJar mod, OwoLinks links) {
        Set<String> missing = new TreeSet<>();
        try {
            patch(mod, links, missing);
            return true;
        } catch (IOException | RuntimeException exception) {
            warn(mod.id() + " " + mod.version() + " (" + mod.path() + ")", exception);
            return false;
        } finally {
            if (!missing.isEmpty()) {
                warn(mod.id() + " " + mod.version() + " skipped patches: " + summarize(missing), null);
            }
        }
    }

    private static void patch(ModJar mod, OwoLinks links, Set<String> missing) throws IOException {
        Path path = mod.path();
        String installedHash = sha256(path);
        String originalHash = installedHash;
        Path source = path;
        Map<String, byte[]> changes;
        try (var jar = new JarFile(path.toFile(), false)) {
            var marker = entry(jar, MARKER);
            if (marker != null) {
                JsonObject record = verifyContents(jar, marker);
                if (record.get("revision").getAsInt() == REVISION
                        && UpstreamOwoPatch.changes(jar, links, mod.id(), null).isEmpty()) return;
                originalHash = record.get("originalSha256").getAsString();
                source = backupPath(path, originalHash);
                if (!Files.isRegularFile(source) || !sha256(source).equals(originalHash)) {
                    throw new IOException("Original backup required to refresh " + path + ": " + source);
                }
            }
        }
        try (var jar = new JarFile(source.toFile(), false)) {
            changes = UpstreamOwoPatch.changes(jar, links, mod.id(), missing);
        }

        Path temporary = Files.createTempFile(path.getParent(), path.getFileName() + ".", ".cmi-patching-tmp");
        try {
            rewrite(source, temporary, changes, originalHash);
            try (var jar = new JarFile(temporary.toFile(), false)) {
                verify(jar, links, mod.id());
            }
            Files.setLastModifiedTime(temporary, Files.getLastModifiedTime(path));
            Path backup = source.equals(path) ? backup(path, originalHash) : source;
            if (!sha256(path).equals(installedHash)) throw new IOException("Original changed during verification: " + path);
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            System.out.println("[CMI/bootstrap] Patched " + mod.id() + " " + mod.version() + "; backup " + backup);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void rewrite(Path source, Path target, Map<String, byte[]> changes, String originalHash) throws IOException {
        try (var jar = new JarFile(source.toFile(), false);
             var out = new JarOutputStream(Files.newOutputStream(target))) {
            MessageDigest contents = digest();
            Set<String> written = new HashSet<>();
            for (var entries = jar.entries(); entries.hasMoreElements();) {
                var original = entries.nextElement();
                String name = original.getName();
                if (name.equals(MARKER) || name.equals(LEGACY_MARKER) || isSignatureFile(name)) continue;
                // Repeated directory entries are legal input but would break the output stream.
                if (!written.add(name)) {
                    if (original.isDirectory()) continue;
                    throw new IOException("Duplicate JAR entry " + name);
                }
                byte[] data = changes.containsKey(name) ? changes.get(name) : entry(jar, original);
                if (data == null) continue;
                var next = new JarEntry(name);
                next.setTime(original.getTime());
                out.putNextEntry(next);
                out.write(data);
                out.closeEntry();
                hashEntry(contents, name, data);
            }
            var marker = new JsonObject();
            marker.addProperty("revision", REVISION);
            marker.addProperty("originalSha256", originalHash);
            marker.addProperty("contentsSha256", HexFormat.of().formatHex(contents.digest()));
            out.putNextEntry(new JarEntry(MARKER));
            out.write(marker.toString().getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
    }

    private static boolean isSignatureFile(String name) {
        String upper = name.toUpperCase(Locale.ROOT);
        return upper.startsWith("META-INF/") && upper.indexOf('/', "META-INF/".length()) == -1
                && (upper.endsWith(".SF") || upper.endsWith(".RSA") || upper.endsWith(".DSA") || upper.endsWith(".EC"));
    }

    private static void verify(JarFile jar, OwoLinks links, String id) throws IOException {
        verifyContents(jar, entry(jar, MARKER));
        if (!UpstreamOwoPatch.changes(jar, links, id, null).isEmpty()) {
            throw new IOException("Required patch is incomplete in " + jar.getName());
        }
    }

    private static JsonObject verifyContents(JarFile jar, byte[] markerBytes) throws IOException {
        var marker = json(markerBytes);
        MessageDigest hash = digest();
        for (var entries = jar.entries(); entries.hasMoreElements();) {
            var next = entries.nextElement();
            if (!next.getName().equals(MARKER)) hashEntry(hash, next.getName(), entry(jar, next));
        }
        if (marker.get("revision").getAsInt() < 1 || marker.get("revision").getAsInt() > REVISION
                || !marker.get("originalSha256").getAsString().matches("[a-f0-9]{64}")
                || !marker.get("contentsSha256").getAsString().equals(HexFormat.of().formatHex(hash.digest()))) {
            throw new IOException("Invalid CMI patch marker or modified patched contents in " + jar.getName());
        }
        return marker;
    }

    private static Path backupPath(Path original, String hash) throws IOException {
        Path destination = original.resolveSibling(original.getFileName() + ".backup");
        if (Files.exists(destination) && sha256(destination).equals(hash)) return destination;
        Path alternative = original.resolveSibling(original.getFileName() + "." + hash + ".backup");
        return Files.exists(destination) || Files.exists(alternative) ? alternative : destination;
    }

    private static Path backup(Path original, String hash) throws IOException {
        Path destination = backupPath(original, hash);
        if (!Files.exists(destination)) {
            Path staged = Files.createTempFile(original.getParent(), original.getFileName() + ".", ".cmi-backup-tmp");
            try {
                Files.copy(original, staged, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                if (!sha256(staged).equals(hash)) throw new IOException("Backup copy did not match " + original);
                Files.move(staged, destination, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(staged);
            }
        }
        if (!sha256(destination).equals(hash)) throw new IOException("Backup content does not match " + destination);
        return destination;
    }

    static JsonObject json(byte[] bytes) {
        return JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    static byte[] entry(JarFile jar, String name) throws IOException {
        var entry = jar.getJarEntry(name);
        return entry == null ? null : entry(jar, entry);
    }

    static byte[] entry(JarFile jar, JarEntry entry) throws IOException {
        try (var in = jar.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }

    private static void hashEntry(MessageDigest hash, String name, byte[] bytes) {
        hash.update(name.getBytes(StandardCharsets.UTF_8));
        hash.update((byte) 0);
        hash.update(digest().digest(bytes));
    }

    static String sha256(Path path) throws IOException {
        MessageDigest digest = digest();
        try (var in = new DigestInputStream(Files.newInputStream(path), digest)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static String summarize(Collection<String> details) {
        if (details.size() <= DETAIL_LIMIT) return String.join("; ", details);
        return String.join("; ", details.stream().limit(DETAIL_LIMIT).toList())
                + " (+" + (details.size() - DETAIL_LIMIT) + " more)";
    }

    private static void warn(String message, Exception exception) {
        System.err.println("[CMI/bootstrap] " + message + (exception == null ? "" : ": " + exception.getMessage()));
        if (exception != null && Boolean.getBoolean("cmi.bootstrap.debug")) exception.printStackTrace(System.err);
    }

    private record ModJar(Path path, String id, String version, boolean nativeMod, boolean patched) {
    }
}
