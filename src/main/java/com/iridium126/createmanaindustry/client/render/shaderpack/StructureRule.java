package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiPredicate;

/**
 * Composable, fail-closed source-structure predicate. Rules thread named {@link Bindings}: an earlier
 * capture (reader path, buffer index, tint variable) feeds later rules such as file lookups, entry
 * derivation and numeric guards. Absence or ambiguity returns empty instead of guessing.
 */
@FunctionalInterface
public interface StructureRule {
    Optional<Bindings> match(SourceView view, Bindings bindings);

    default Optional<Bindings> match(SourceView view) {
        return match(view, Bindings.EMPTY);
    }

    default boolean matches(SourceView view) {
        return match(view).isPresent();
    }

    default StructureRule and(StructureRule next) {
        return all(this, next);
    }

    default StructureRule or(StructureRule alternate) {
        return any(this, alternate);
    }

    default StructureRule negate() {
        return not(this);
    }

    static StructureRule all(StructureRule... rules) {
        var list = List.of(rules);
        return (view, state) -> {
            Bindings current = state;
            for (var rule : list) {
                var next = rule.match(view, current);
                if (next.isEmpty()) return Optional.empty();
                current = next.get();
            }
            return Optional.of(current);
        };
    }

    static StructureRule any(StructureRule... rules) {
        var list = List.of(rules);
        return (view, state) -> {
            for (var rule : list) {
                var next = rule.match(view, state);
                if (next.isPresent()) return next;
            }
            return Optional.empty();
        };
    }

    static StructureRule not(StructureRule rule) {
        return (view, state) -> rule.match(view, state).isEmpty() ? Optional.of(state) : Optional.empty();
    }

    static StructureRule where(BiPredicate<SourceView, Bindings> predicate) {
        return (view, state) -> predicate.test(view, state) ? Optional.of(state) : Optional.empty();
    }

    static StructureRule bind(String name, String value) {
        return (view, state) -> value == null ? Optional.empty() : Optional.of(state.with(name, value));
    }

    static StructureRule anyText(String regex, String... names) {
        return anyText(SourcePattern.of(regex, names));
    }

    static StructureRule anyText(SourcePattern pattern) {
        return (view, state) -> view.findFirst(pattern).map(found -> state.withAll(found.captures()));
    }

    static StructureRule file(String pathOrSuffix, String regex, String... names) {
        return file(pathOrSuffix, SourcePattern.of(regex, names));
    }

    static StructureRule file(String pathOrSuffix, SourcePattern pattern) {
        return (view, state) -> view.findIn(pathOrSuffix, pattern, false)
                .map(found -> state.withAll(found.captures()));
    }

    static StructureRule fileRaw(String pathOrSuffix, String regex, String... names) {
        return fileRaw(pathOrSuffix, SourcePattern.of(regex, names));
    }

    static StructureRule fileRaw(String pathOrSuffix, SourcePattern pattern) {
        return (view, state) -> view.findIn(pathOrSuffix, pattern, true)
                .map(found -> state.withAll(found.captures()));
    }

    static StructureRule fileContains(String pathOrSuffix, String regex) {
        return file(pathOrSuffix, SourcePattern.of(regex));
    }

    static StructureRule fileAt(String pathBinding, String regex, String... names) {
        return fileAt(pathBinding, SourcePattern.of(regex, names));
    }

    static StructureRule fileAt(String pathBinding, SourcePattern pattern) {
        return (view, state) -> {
            String path = state.text(pathBinding);
            if (path == null) return Optional.empty();
            return view.findIn(path, pattern, false).map(found -> state.withAll(found.captures()));
        };
    }

    /** One regex plus capture names evaluated against the same source file as sibling patterns. */
    record FilePattern(SourcePattern pattern) {
        public static FilePattern of(String regex, String... names) {
            return new FilePattern(SourcePattern.of(regex, names));
        }
    }

    /** Binds the path of the unique file that satisfies every pattern; zero or multiple matches fail closed. */
    static StructureRule locate(String pathBinding, FilePattern... patterns) {
        return locate(pathBinding, (view, entry) -> true, patterns);
    }

    static StructureRule locate(String pathBinding, BiPredicate<SourceView, SourceView.Entry> filter,
            FilePattern... patterns) {
        var list = List.of(patterns);
        return (view, state) -> {
            SourceView.Entry matched = null;
            Map<String, String> captures = null;
            for (var entry : view.entries()) {
                var found = new LinkedHashMap<String, String>();
                boolean satisfied = true;
                for (var filePattern : list) {
                    var values = view.captures(entry, filePattern.pattern(), false);
                    if (values == null) {
                        satisfied = false;
                        break;
                    }
                    found.putAll(values);
                }
                if (!satisfied || !filter.test(view, entry)) continue;
                if (matched != null) return Optional.empty();
                matched = entry;
                captures = found;
            }
            if (matched == null) return Optional.empty();
            return Optional.of(state.with(pathBinding, matched.path()).withAll(captures));
        };
    }

    /** Derives the composite entry and its index from a previously bound reader path. */
    static StructureRule entryOf(String readerBinding, String entryBinding, String indexBinding) {
        return (view, state) -> {
            String reader = state.text(readerBinding);
            if (reader == null) return Optional.empty();
            String entry = view.preferredCompositeEntry(reader);
            if (entry == null) return Optional.empty();
            int index = SourceView.compositeIndex(entry);
            if (index < 0) return Optional.empty();
            return Optional.of(state.with(entryBinding, entry).with(indexBinding, Integer.toString(index)));
        };
    }

    static StructureRule entryContains(String entryBinding, String regex) {
        return fileAt(entryBinding, SourcePattern.of(regex));
    }

    /** Passes when the inventory carries no family markers or includes this structurally detected family. */
    static StructureRule family(ShaderPackFamily family) {
        return where((view, state) -> {
            var detected = view.families();
            return detected.isEmpty() || detected.contains(family);
        });
    }

    /** Requires the inventory to positively detect this family (minimal fixtures must satisfy the source rules). */
    static StructureRule detectedFamily(ShaderPackFamily family) {
        return where((view, state) -> view.families().contains(family));
    }
}
