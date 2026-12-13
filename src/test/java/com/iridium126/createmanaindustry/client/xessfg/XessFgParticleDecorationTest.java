package com.iridium126.createmanaindustry.client.xessfg;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** The motion side effect is appended to the STOCK particle programs, so it may only read names they declare. */
class XessFgParticleDecorationTest {
    private static final Pattern DECLARED = Pattern.compile(
            "(?m)^\\s*(?:flat\\s+)?(?:in|uniform|out)\\s+\\w+\\s+(\\w+)\\s*(?:\\[[^]]*])?\\s*;(?:\\s*//.*)?$");
    private static final Pattern PUBLISH = Pattern.compile("cmiFgPublish\\(([^;]*)\\);");
    /** Plain values only: function calls and swizzle/member reads belong to something already checked. */
    private static final Pattern VALUE = Pattern.compile("(?<!\\.)\\b[A-Za-z_]\\w*\\b(?!\\s*\\()");

    @Test
    void publishReadsOnlyNamesTheStockFragmentDeclares() throws Exception {
        for (String program : List.of("additive", "textured", "model")) {
            String fragment = stock(program + ".fsh");
            var decorated = XessFgGpuShaderSources.particle(program + ".vsh", stock(program + ".vsh"), fragment);
            assertNotNull(decorated, program + " program was not decorated");
            Set<String> declared = new HashSet<>();
            var declaration = DECLARED.matcher(fragment);
            while (declaration.find()) declared.add(declaration.group(1));
            // Only the generated main counts: the helper library defines cmiFgPublish itself.
            String main = decorated.fragment().substring(decorated.fragment().lastIndexOf("void main() {"));
            var publish = PUBLISH.matcher(main);
            assertTrue(publish.find(), program + ".fsh: no motion publish appended");
            var value = VALUE.matcher(publish.group(1));
            while (value.find()) {
                String name = value.group();
                if (!name.equals("true") && !name.equals("false"))
                    assertTrue(declared.contains(name), program + ".fsh: motion publish reads undeclared " + name);
            }
        }
    }

    private static String stock(String file) throws Exception {
        try (var source = XessFgParticleDecorationTest.class.getResourceAsStream(
                "/assets/createmanaindustry/shaders/particles/" + file)) {
            assertNotNull(source, file);
            return "#version 450 core\n" + new String(source.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
