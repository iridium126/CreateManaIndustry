package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StructureRulesTest {
    @Test void rulesThreadCapturesAcrossLayersAndFailClosedOnAmbiguity() {
        var inventory = ShaderPackInventory.of(Map.of(
                "world0/composite.fsh", "#include \"/program/scene.glsl\"",
                "program/scene.glsl", """
                        uniform sampler2D colortex1;
                        void main() {
                            vec3 scene = texelFetch(colortex1, ivec2(0), 0).rgb;
                            scene = pow(scene, vec3(2.2));
                        }
                        """));
        var rule = StructureRule.all(
                StructureRule.locate("reader",
                        StructureRule.FilePattern.of("vec3\\s+([A-Za-z_]\\w*)\\s*=\\s*texelFetch\\s*\\(\\s*colortex(\\d+)\\b", "lhs", "buffer")),
                StructureRule.entryOf("reader", "entry", "index"),
                StructureRule.bind("gamma", "2.2"));
        var bindings = rule.match(SourceView.of(inventory)).orElseThrow();
        assertEquals("program/scene.glsl", bindings.text("reader"));
        assertEquals("1", bindings.text("buffer"));
        assertEquals("world0/composite.fsh", bindings.text("entry"));
        assertEquals("0", bindings.text("index"));

        var duplicate = ShaderPackInventory.of(Map.of(
                "a.glsl", "x = texture(colortex0, uv);",
                "b.glsl", "y = texture(colortex0, uv);"));
        assertTrue(StructureRule.locate("reader",
                StructureRule.FilePattern.of("=\\s*texture\\s*\\(\\s*colortex(\\d+)", "buffer"))
                .match(SourceView.of(duplicate)).isEmpty(), "multiple matching readers must fail closed");
        assertTrue(StructureRule.all(StructureRule.anyText("colortex"), StructureRule.not(StructureRule.anyText("colortex")))
                .match(SourceView.of(duplicate)).isEmpty());
    }

    @Test void sceneRuleDerivesBufferGammaAndEntryIndexFromStructure() {
        var inventory = ShaderPackInventory.of(Map.of(
                "world0/composite1.fsh", "#include \"/program/power.glsl\"",
                "program/power.glsl", """
                        uniform sampler2D colortex1;
                        void main() {
                            vec3 scene = texelFetch(colortex1, ivec2(0), 0).rgb;
                            scene = pow(scene, vec3(2.2));
                        }
                        """));
        var resolved = NativeSceneContract.resolve(inventory);
        assertNotNull(resolved.selected());
        assertEquals("forward-power", resolved.selected().id());
        assertEquals(1, resolved.selected().buffer());
        assertEquals(2.2f, resolved.selected().gamma(), 1e-5f);
        assertEquals(1, resolved.selected().compositeIndex());
        assertEquals("program/power.glsl", resolved.selected().readerPath());
        assertTrue(resolved.selected().acceptsActiveSource(inventory.source("program/power.glsl")));
    }
}
