package com.iridium126.createmanaindustry.client.render.shaderpack;

import com.iridium126.createmanaindustry.client.particles.shaderpack.MaterialRules;
import com.iridium126.createmanaindustry.client.particles.shaderpack.ReceiverRules;
import com.iridium126.createmanaindustry.client.xessfg.XessFgPack;
import com.iridium126.createmanaindustry.client.xessfg.XessFgRules;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShaderPackCatalogTest {
    @Test void everyFamilyHasOneConsistentCatalogEntry() {
        for (var family:ShaderPackFamily.values()) {
            var entry=ShaderPackCatalog.entry(family);
            assertNotNull(entry,family.id());
            assertEquals(family,entry.family(),family.id());
            assertTrue(entry.predicates().size()>=2,family.id());
            for (var scene:SceneRules.ALL) if (scene.family().equals(family.id()))
                assertNotNull(ShaderPackFamily.byId(scene.family()),scene.id());
        }
        for (var rule:XessFgRules.rules()) {
            assertNotNull(rule.identity(),rule.family().id());
            assertSame(rule.identity(),rule.family().xessFg(),rule.family().id());
            assertNotNull(rule.structure(),rule.family().id());
        }
        assertEquals(XessFgPack.values().length,XessFgRules.identities().size());
        assertFalse(MaterialRules.declaredSupported("makeup"));
        assertNull(ReceiverRules.forwardContract("makeup"));
        assertNull(ShaderPackCatalog.leaf(ShaderPackFamily.MAKEUP));
        var bslForward=ReceiverRules.forwardContract("bsl");
        assertNotNull(bslForward);
        assertEquals("GetLighting",bslForward.lightingFunction());
        assertEquals(java.util.List.of("GetShadow","GetSubsurfaceShadow","GetCloudShadow"),
                bslForward.rules().stream().map(ReceiverRules.VisibilityRule::name).toList());
        assertTrue(bslForward.rules().getFirst().required());
        assertNull(ReceiverRules.forwardContract("complementary"));
        var bslScene=SceneRules.ALL.stream().filter(scene->scene.family().equals("bsl")).findFirst().orElseThrow();
        assertEquals("forward-alpha-blend",bslScene.id());
        assertTrue(bslScene.alphaBlendEncoding());
        var complementary=SceneRules.ALL.stream().filter(scene->scene.family().equals("complementary")).toList();
        assertEquals(2,complementary.size());
        assertTrue(complementary.stream().anyMatch(scene->scene.id().equals("rethinking-forward-power")&&scene.priority()==1));
        assertTrue(complementary.stream().anyMatch(scene->scene.id().equals("forward-power")&&scene.priority()==0));
        assertEquals(10009,ShaderPackCatalog.leaf(ShaderPackFamily.COMPLEMENTARY).material());
        assertTrue(ShaderPackCatalog.leaf(ShaderPackFamily.COMPLEMENTARY).terrainJitter());
    }

    @Test void optionBindingsAreCatalogOwnedAndComplete() {
        assertEquals(34,ShaderPackCatalog.optionBindings().size());
        assertEquals(ShaderPackCatalog.optionBindings().size(),PackOptionBindings.all().size());
        for (var binding:PackOptionBindings.all()) {
            assertSame(binding,ShaderPackCatalog.option(binding.key()),binding.key());
            assertNotNull(PackOptionBindings.find(binding.key()),binding.key());
        }
        assertNotNull(PackOptionBindings.find("Rain_Drops"));
        assertNotNull(PackOptionBindings.find("Refraction"));
        assertNull(PackOptionBindings.find("RAD_DROPS"));
        assertSame(ShaderPackFamily.BSL,PackOptionBindings.ALPHA_BLEND.family());
        assertEquals("makeup",ShaderPackFamily.byId("makeup").id());
        assertEquals(ShaderPackFamily.KAPPA,ShaderPackFamily.byId("kappa"));
        assertNull(ShaderPackFamily.byId("missing"));
    }

    @Test void newFamiliesKeepSceneWithoutInventingOtherCapabilities() {
        for (var family:java.util.List.of(ShaderPackFamily.MAKEUP,ShaderPackFamily.KAPPA,
                ShaderPackFamily.VANILLA_PLUS,ShaderPackFamily.DRDESTENS,ShaderPackFamily.SUPER_DUPER_VANILLA)) {
            var entry=ShaderPackCatalog.entry(family);
            assertTrue(SceneRules.ALL.stream().anyMatch(scene->scene.family().equals(family.id())),family.id());
            assertFalse(MaterialRules.declaredSupported(family.id()),family.id());
            assertNull(ReceiverRules.forwardContract(family.id()),family.id());
            assertNull(entry.leaf(),family.id());
            assertTrue(entry.options().isEmpty(),family.id());
        }
    }
}
