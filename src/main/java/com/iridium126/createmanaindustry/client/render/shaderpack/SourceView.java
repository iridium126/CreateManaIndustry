package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read-only structural view over pack sources or raw shader texts used by {@link StructureRule}s. */
public final class SourceView {
    public record Entry(String path, String raw, String code) {}

    public record Found(Entry entry, Map<String, String> captures) {}

    private static final Pattern INCLUDE = Pattern.compile("(?m)^\\s*#include\\s+[\"<]([^\">]+)[\">]");
    private static final Pattern COMPOSITE_ENTRY = Pattern.compile("^(?:world0/)?composite(\\d*)\\.fsh$");
    private static final Pattern NUMBER_DEFINE = Pattern.compile(
            "(?:#define\\s+|(?:const\\s+)?float\\s+)(\\w+)\\s*[:=]?\\s*([-+]?[0-9]*\\.?[0-9]+)");

    private record MatchKey(String path, SourcePattern pattern, boolean raw) {}

    private static final int VIEW_CACHE_LIMIT = 16;
    private static final Map<String, SourceView> VIEW_CACHE = new LinkedHashMap<>(VIEW_CACHE_LIMIT, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, SourceView> eldest) {
            return size() > VIEW_CACHE_LIMIT;
        }
    };

    private final List<Entry> entries;
    private final Map<String, Entry> byPath;
    private final ShaderPackInventory inventory;
    private Map<String, List<String>> includes;
    private Map<String, List<String>> includers;
    private Map<String, Float> numbers;
    private List<ShaderPackFamily> families;
    private final Map<MatchKey, Optional<Map<String, String>>> matches = new java.util.concurrent.ConcurrentHashMap<>();

    private SourceView(List<Entry> entries, ShaderPackInventory inventory) {
        this.entries = List.copyOf(entries);
        var index = new LinkedHashMap<String, Entry>();
        for (Entry entry : entries) index.putIfAbsent(entry.path(), entry);
        this.byPath = Collections.unmodifiableMap(index);
        this.inventory = inventory;
    }

    public static SourceView of(ShaderPackInventory inventory) {
        synchronized (VIEW_CACHE) {
            SourceView cached = VIEW_CACHE.get(inventory.digest());
            if (cached != null) return cached;
        }
        var entries = new ArrayList<Entry>(inventory.sources().size());
        inventory.sources().forEach((path, text) -> entries.add(new Entry(path, text, ShaderPackInventory.code(text))));
        var view = new SourceView(entries, inventory);
        synchronized (VIEW_CACHE) {
            VIEW_CACHE.put(inventory.digest(), view);
        }
        return view;
    }

    public static SourceView ofNamedTexts(Map<String, String> texts) {
        var entries = new ArrayList<Entry>(texts.size());
        texts.forEach((path, text) -> {
            String value = text == null ? "" : text;
            entries.add(new Entry(ShaderPackInventory.normalize(path), value, ShaderPackInventory.code(value)));
        });
        return new SourceView(entries, null);
    }

    public static SourceView ofTexts(List<String> texts) {
        var entries = new ArrayList<Entry>(texts.size());
        for (int index = 0; index < texts.size(); index++) {
            String value = texts.get(index) == null ? "" : texts.get(index);
            entries.add(new Entry("text" + index, value, ShaderPackInventory.code(value)));
        }
        return new SourceView(entries, null);
    }

    public List<Entry> entries() {
        return entries;
    }

    public ShaderPackInventory inventory() {
        return inventory;
    }

    /** Direct path, then a unique trailing-path match; null when missing or ambiguous. */
    public Entry entry(String pathOrSuffix) {
        if (pathOrSuffix == null || pathOrSuffix.isEmpty()) return null;
        String normalized = ShaderPackInventory.normalize(pathOrSuffix);
        Entry direct = byPath.get(normalized);
        if (direct != null) return direct;
        Entry found = null;
        for (Entry entry : entries) {
            if (!entry.path().endsWith("/" + normalized)) continue;
            if (found != null) return null;
            found = entry;
        }
        return found;
    }

    public boolean has(String pathOrSuffix) {
        return entry(pathOrSuffix) != null;
    }

    public String code(String pathOrSuffix) {
        Entry entry = entry(pathOrSuffix);
        return entry == null ? "" : entry.code();
    }

    public String raw(String pathOrSuffix) {
        Entry entry = entry(pathOrSuffix);
        return entry == null ? "" : entry.raw();
    }

    public Optional<Found> findFirst(SourcePattern pattern) {
        return findFirst(pattern, false);
    }

    public Optional<Found> findFirstRaw(SourcePattern pattern) {
        return findFirst(pattern, true);
    }

    private Optional<Found> findFirst(SourcePattern pattern, boolean raw) {
        for (Entry entry : entries) {
            var captures = captures(entry, pattern, raw);
            if (captures != null) return Optional.of(new Found(entry, captures));
        }
        return Optional.empty();
    }

    public Optional<Found> findIn(String pathOrSuffix, SourcePattern pattern, boolean raw) {
        Entry entry = entry(pathOrSuffix);
        if (entry == null) return Optional.empty();
        var captures = captures(entry, pattern, raw);
        return captures == null ? Optional.empty() : Optional.of(new Found(entry, captures));
    }

    /** Cached per-file, per-pattern match; rules reuse the same compiled patterns across capabilities. */
    public Map<String, String> captures(Entry entry, SourcePattern pattern, boolean raw) {
        var key = new MatchKey(entry.path(), pattern, raw);
        var cached = matches.get(key);
        if (cached != null) return cached.orElse(null);
        var value = Optional.ofNullable(pattern.captures(raw ? entry.raw() : entry.code()));
        matches.put(key, value);
        return value.orElse(null);
    }

    public List<ShaderPackFamily> families() {
        if (families == null) families = inventory == null ? List.of() : ShaderPackFamily.detect(inventory);
        return families;
    }

    /** Numeric constants from {@code #define}/{@code float}/{@code const float} declarations, first match wins. */
    public Map<String, Float> numbers() {
        if (numbers != null) return numbers;
        var result = new LinkedHashMap<String, Float>();
        for (Entry entry : entries) {
            Matcher matcher = NUMBER_DEFINE.matcher(entry.code());
            while (matcher.find()) {
                String name = matcher.group(1);
                if (result.containsKey(name)) continue;
                try {
                    result.put(name, Float.parseFloat(matcher.group(2)));
                } catch (NumberFormatException ignored) {
                    // non-numeric value is not a contract constant
                }
            }
        }
        return numbers = Collections.unmodifiableMap(result);
    }

    /**
     * Finds the composite program entry that reaches a reader file and returns its path, preferring
     * {@code world0/}, then a root-level entry. Returns null when no entry includes the reader.
     */
    public String preferredCompositeEntry(String readerPath) {
        String reader = ShaderPackInventory.normalize(readerPath);
        if (!byPath.containsKey(reader)) return null;
        var candidates = new LinkedHashSet<String>();
        if (COMPOSITE_ENTRY.matcher(reader).matches()) candidates.add(reader);
        var seen = new HashSet<String>();
        var queue = new ArrayDeque<String>();
        seen.add(reader);
        queue.add(reader);
        var reverse = includers();
        while (!queue.isEmpty()) {
            String target = queue.poll();
            for (String parent : reverse.getOrDefault(target, List.of())) {
                if (!seen.add(parent)) continue;
                queue.add(parent);
                if (COMPOSITE_ENTRY.matcher(parent).matches()) candidates.add(parent);
            }
        }
        return candidates.stream()
                .min(Comparator.comparingInt(SourceView::entryRank)
                        .thenComparingInt(String::length).thenComparing(Comparator.naturalOrder()))
                .orElse(null);
    }

    public static int compositeIndex(String entryPath) {
        Matcher matcher = COMPOSITE_ENTRY.matcher(ShaderPackInventory.normalize(entryPath));
        if (!matcher.matches()) return -1;
        return matcher.group(1).isEmpty() ? 0 : Integer.parseInt(matcher.group(1));
    }

    /** Comment-masked text of a file plus every transitively included source. */
    public String includeClosureCode(String pathOrSuffix) {
        Entry root = entry(pathOrSuffix);
        if (root == null) return "";
        var seen = new LinkedHashSet<String>();
        var queue = new ArrayDeque<Entry>();
        var out = new StringBuilder();
        queue.add(root);
        var edges = includes();
        while (!queue.isEmpty()) {
            Entry current = queue.poll();
            if (!seen.add(current.path())) continue;
            out.append(current.code()).append('\n');
            for (String target : edges.getOrDefault(current.path(), List.of())) {
                Entry child = byPath.get(target);
                if (child != null) queue.add(child);
            }
        }
        return out.toString();
    }

    private static int entryRank(String path) {
        return path.startsWith("world0/") ? 0 : path.indexOf('/') < 0 ? 1 : 2;
    }

    /** Include edges are resolved once, relative to the including file with a shader-root fallback. */
    private Map<String, List<String>> includes() {
        if (includes != null) return includes;
        var forward = new LinkedHashMap<String, List<String>>();
        for (Entry entry : entries) {
            Matcher matcher = INCLUDE.matcher(entry.code());
            while (matcher.find()) {
                String target = resolveInclude(entry.path(), matcher.group(1));
                if (target != null) forward.computeIfAbsent(entry.path(), key -> new ArrayList<>()).add(target);
            }
        }
        forward.replaceAll((key, value) -> List.copyOf(value));
        return includes = Collections.unmodifiableMap(forward);
    }

    private Map<String, List<String>> includers() {
        if (includers != null) return includers;
        var reverse = new LinkedHashMap<String, List<String>>();
        includes().forEach((from, targets) -> {
            for (String target : targets) reverse.computeIfAbsent(target, key -> new ArrayList<>()).add(from);
        });
        reverse.replaceAll((key, value) -> List.copyOf(value));
        return includers = Collections.unmodifiableMap(reverse);
    }

    private String resolveInclude(String from, String include) {
        if (include.startsWith("/")) return resolvePath(ShaderPackInventory.normalize(include.substring(1)));
        int slash = from.lastIndexOf('/');
        String relative = slash < 0 ? include : from.substring(0, slash + 1) + include;
        String resolved = resolvePath(relative);
        if (resolved != null) return resolved;
        return resolvePath(include);
    }

    private String resolvePath(String path) {
        String normalized;
        try {
            normalized = ShaderPackInventory.normalize(Path.of(path.replace('\\', '/')).normalize().toString());
        } catch (RuntimeException invalid) {
            normalized = ShaderPackInventory.normalize(path);
        }
        if (byPath.containsKey(normalized)) return normalized;
        Entry entry = entry(normalized);
        return entry == null ? null : entry.path();
    }
}
