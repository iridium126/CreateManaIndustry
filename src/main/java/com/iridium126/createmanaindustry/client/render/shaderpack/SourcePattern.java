package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Compiled source regex plus ordered capture names; comment masking is supplied by callers. */
public final class SourcePattern {
    private final Pattern pattern;
    private final String[] names;

    private SourcePattern(Pattern pattern, String[] names) {
        this.pattern = pattern;
        this.names = names;
    }

    public static SourcePattern of(String regex, String... names) {
        return new SourcePattern(Pattern.compile(regex, Pattern.DOTALL), names.clone());
    }

    public boolean matches(String code) {
        return pattern.matcher(code).find();
    }

    /** Returns named captures for the first match, or null when the source structure is absent. */
    public Map<String, String> captures(String code) {
        Matcher matcher = pattern.matcher(code);
        if (!matcher.find()) return null;
        if (names.length > matcher.groupCount())
            throw new IllegalStateException("pattern has " + matcher.groupCount() + " groups for " + names.length
                    + " bindings: " + pattern.pattern());
        var result = new LinkedHashMap<String, String>();
        for (int index = 0; index < names.length; index++) result.put(names[index], matcher.group(index + 1));
        return result;
    }

    public Pattern pattern() {
        return pattern;
    }

    public List<String> names() {
        return List.of(names);
    }
}
