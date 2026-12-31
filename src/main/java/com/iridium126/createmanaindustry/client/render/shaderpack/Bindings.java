package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Named source captures produced by composed {@link StructureRule}s; later rules may consume earlier bindings. */
public record Bindings(Map<String, String> values) {
    public static final Bindings EMPTY = new Bindings(Map.of());

    public Bindings {
        values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    public boolean has(String name) {
        return values.containsKey(name);
    }

    public String text(String name) {
        return values.get(name);
    }

    public float number(String name) {
        String value = values.get(name);
        if (value == null) throw new IllegalArgumentException("missing binding " + name);
        try {
            return Float.parseFloat(value);
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException("non-numeric binding " + name + "=" + value, failure);
        }
    }

    public int integer(String name) {
        String value = values.get(name);
        if (value == null) throw new IllegalArgumentException("missing binding " + name);
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException("non-integer binding " + name + "=" + value, failure);
        }
    }

    public Bindings with(String name, String value) {
        if (name == null || value == null) return this;
        var copy = new LinkedHashMap<>(values);
        copy.put(name, value);
        return new Bindings(copy);
    }

    public Bindings withAll(Map<String, String> more) {
        if (more == null || more.isEmpty()) return this;
        var copy = new LinkedHashMap<>(values);
        for (var entry : more.entrySet())
            if (entry.getKey() != null && entry.getValue() != null) copy.put(entry.getKey(), entry.getValue());
        return new Bindings(copy);
    }
}
