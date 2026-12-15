package com.iridium126.createmanaindustry.infrastructure.data;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

/**
 * Contract checks for the Mana Industry advancement chapter and the
 * thehexbook entries that reference it.
 */
class AdvancementResourceTest {

    private static final String ADVANCEMENT_DIR = "/data/createmanaindustry/advancement/manaindustry";
    private static final String BOOK_DIR =
            "/assets/hexcasting/patchouli_books/thehexbook/en_us/entries";

    @Test
    void chapterAdvancementsFormValidTreeWithTranslations() throws Exception {
        List<Path> files = jsonFiles(ADVANCEMENT_DIR);
        assertFalse(files.isEmpty(), ADVANCEMENT_DIR);

        Map<String, JsonObject> byPath = new java.util.TreeMap<>();
        Set<String> ids = new HashSet<>();
        for (Path file : files) {
            JsonObject json = read(file);
            String path = file.getFileName().toString().replace(".json", "");
            byPath.put(path, json);
            ids.add("createmanaindustry:manaindustry/" + path);
        }
        assertTrue(ids.contains("createmanaindustry:manaindustry/root"), "chapter root missing");

        JsonObject zh = readResource("/assets/createmanaindustry/lang/zh_cn.json");
        JsonObject en = readResource("/assets/createmanaindustry/lang/en_us.json");

        for (var entry : byPath.entrySet()) {
            String path = entry.getKey();
            JsonObject json = entry.getValue();
            if (json.has("parent")) {
                String parent = json.get("parent").getAsString();
                assertTrue(ids.contains(parent), path + " has unknown parent " + parent);
            }
            if (json.has("display")) {
                JsonObject display = json.getAsJsonObject("display");
                assertLang(display.getAsJsonObject("title"), zh, en, path + " title");
                assertLang(display.getAsJsonObject("description"), zh, en, path + " description");
                assertTrue(display.getAsJsonObject("icon").has("id"), path + " icon missing id");
            }
            JsonObject criteria = json.getAsJsonObject("criteria");
            assertNotNull(criteria, path + " has no criteria");
            assertTrue(criteria.size() > 0, path + " has empty criteria");
            Set<String> refs = new HashSet<>();
            for (String key : criteria.keySet()) {
                String trigger = criteria.getAsJsonObject(key).get("trigger").getAsString();
                assertTrue(trigger.equals("minecraft:inventory_changed")
                                || trigger.startsWith("createmanaindustry:"),
                        path + " uses unexpected trigger " + trigger);
            }
            JsonArray requirements = json.getAsJsonArray("requirements");
            assertNotNull(requirements, path + " has no requirements");
            requirements.forEach(group -> group.getAsJsonArray().forEach(ref -> refs.add(ref.getAsString())));
            assertEquals(criteria.keySet(), refs, path + " requirements do not match criteria");
        }

        // The story gate is an invisible AND of one chapter item and enlightenment.
        JsonObject storyGate = byPath.get("story_unlock");
        assertNotNull(storyGate, "story_unlock.json missing");
        assertFalse(storyGate.has("display"), "story_unlock must stay out of the advancement tree");
        JsonObject criteria = storyGate.getAsJsonObject("criteria");
        assertTrue(criteria.has("has_quenched_allay"));
        assertTrue(criteria.has("has_allay_burner"));
        assertTrue(criteria.has("enlightened"));
        assertEquals("createmanaindustry:enlightened",
                criteria.getAsJsonObject("enlightened").get("trigger").getAsString());
        JsonArray requirements = storyGate.getAsJsonArray("requirements");
        assertEquals(2, requirements.size());
        assertEquals(2, requirements.get(0).getAsJsonArray().size());
        assertEquals(1, requirements.get(1).getAsJsonArray().size());
        assertEquals("enlightened", requirements.get(1).getAsJsonArray().get(0).getAsString());
        assertModCondition(storyGate, "hexcasting");

        assertModCondition(byPath.get("blue_thing"), "hexcasting");
    }

    @Test
    void storyAndReturnMindEntriesMatchDesign() throws IOException {
        JsonObject zh = readResource("/assets/createmanaindustry/lang/zh_cn.json");
        JsonObject en = readResource("/assets/createmanaindustry/lang/en_us.json");

        JsonObject story = readResource(BOOK_DIR + "/createmanaindustry/dredging_rite.json");
        assertEquals("hexcasting:greatwork", story.get("category").getAsString());
        assertEquals("minecraft:music_disc_11", story.get("icon").getAsString());
        assertEquals("createmanaindustry:manaindustry/story_unlock", story.get("advancement").getAsString());
        assertEquals("hexcasting.entry.createmanaindustry.dredging_rite", story.get("name").getAsString());
        assertEquals("疏导仪式", zh.get(story.get("name").getAsString()).getAsString());
        assertEquals(2, story.getAsJsonArray("pages").size());
        for (int i = 1; i <= 2; i++) {
            String key = "hexcasting.page.createmanaindustry.dredging_rite." + i;
            assertTrue(zh.has(key), "missing " + key);
            assertTrue(en.has(key), "missing " + key);
        }
        assertFalse(zh.has("hexcasting.page.createmanaindustry.dredging_rite.3"),
                "merged story must not leave a third page key");
        assertFalse(zh.has("hexcasting.page.createmanaindustry.dredging_rite.4"),
                "merged story must not leave a fourth page key");
        String zhStory1 = zh.get("hexcasting.page.createmanaindustry.dredging_rite.1").getAsString();
        String zhStory2 = zh.get("hexcasting.page.createmanaindustry.dredging_rite.2").getAsString();
        assertTrue(zhStory1.contains("我曾做过一些不太人道的实验"), "story pages 1 and 2 must be merged");
        assertTrue(zhStory2.contains("但这种转变有些太过粗暴了"), "story pages 3 and 4 must be merged");
        assertTrue(zhStory2.contains("$(l:patterns/great_spells/return_mind)疏导仪式/$"),
                "merged story page 2 must link the dredging rite text to the return_mind entry");

        JsonObject returnMind = readResource(BOOK_DIR + "/patterns/great_spells/return_mind.json");
        assertEquals("hexcasting:patterns/great_spells", returnMind.get("category").getAsString());
        assertEquals("hexcasting.action.createmanaindustry:return_mind", returnMind.get("name").getAsString());
        JsonArray returnMindPages = returnMind.getAsJsonArray("pages");
        assertEquals(2, returnMindPages.size());
        JsonObject page = returnMindPages.get(0).getAsJsonObject();
        assertEquals("createmanaindustry:return_mind", page.get("op_id").getAsString());
        assertEquals("entity, vector", page.get("input").getAsString());
        JsonObject secondPage = returnMindPages.get(1).getAsJsonObject();
        assertEquals("patchouli:text", secondPage.get("type").getAsString());
        assertEquals("hexcasting.page.createmanaindustry.return_mind.2", secondPage.get("text").getAsString());
        String textKey = page.get("text").getAsString();
        String zhText = zh.get(textKey).getAsString();
        String enText = en.get(textKey).getAsString();
        String zhSecond = zh.get(secondPage.get("text").getAsString()).getAsString();
        String enSecond = en.get(secondPage.get("text").getAsString()).getAsString();
        assertTrue(zhText.startsWith("我得先提醒后来者：滥用这个法术，可能会召来"),
                "return_mind page must open with the abuse warning");
        assertTrue(zhText.endsWith("让淤积的悦灵在现世决堤。"),
                "return_mind first page must contain only the warning paragraph");
        assertTrue(zhSecond.startsWith("但它本身只是"), "second paragraph must start on page 2");
        assertTrue(zhSecond.contains("$(l:patterns/great_spells/brainsweep)$(action)剥离意识/$"));
        assertTrue(enText.startsWith("Let me warn whoever comes after me first: abuse this spell"),
                "English return_mind page must open with the abuse warning");
        assertTrue(enSecond.contains("$(l:patterns/great_spells/brainsweep)$(action)Flay Mind/$"),
                "English return_mind page 2 must describe the reverse of Flay Mind");
        for (String forbidden : List.of("阈值", "配置", "单次施法", "stormSpellThreshold", "stormSpellSummon")) {
            assertFalse(zhText.contains(forbidden), "return_mind page must not mention " + forbidden);
            assertFalse(enText.contains(forbidden), "return_mind page must not mention " + forbidden);
            assertFalse(zhSecond.contains(forbidden), "return_mind page must not mention " + forbidden);
            assertFalse(enSecond.contains(forbidden), "return_mind page must not mention " + forbidden);
        }
    }

    private static void assertLang(JsonObject component, JsonObject zh, JsonObject en, String source) {
        String key = component.get("translate").getAsString();
        assertTrue(zh.has(key), source + ": missing zh_cn key " + key);
        assertTrue(en.has(key), source + ": missing en_us key " + key);
        assertFalse(zh.get(key).getAsString().isBlank(), source + ": empty zh_cn key " + key);
        assertFalse(en.get(key).getAsString().isBlank(), source + ": empty en_us key " + key);
    }

    private static void assertModCondition(JsonObject json, String mod) {
        assertNotNull(json, "missing advancement");
        JsonArray conditions = json.getAsJsonArray("neoforge:conditions");
        assertNotNull(conditions, "missing neoforge:conditions");
        boolean found = false;
        for (JsonElement condition : conditions) {
            JsonObject object = condition.getAsJsonObject();
            if ("createmanaindustry:optional_mod".equals(object.get("type").getAsString())
                    && mod.equals(object.get("modid").getAsString())) {
                found = true;
                break;
            }
        }
        assertTrue(found, "missing optional_mod condition for " + mod);
    }

    private static JsonObject read(Path path) throws IOException {
        return JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private static JsonObject readResource(String name) throws IOException {
        try (var stream = AdvancementResourceTest.class.getResourceAsStream(name)) {
            assertNotNull(stream, name);
            return JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8))
                    .getAsJsonObject();
        }
    }

    private static List<Path> jsonFiles(String resourceDir) throws IOException, URISyntaxException {
        URL url = AdvancementResourceTest.class.getResource(resourceDir);
        assertNotNull(url, resourceDir);
        assertEquals("file", url.getProtocol(), resourceDir + " must be a directory on the test classpath");
        try (Stream<Path> files = Files.walk(Path.of(url.toURI()))) {
            return files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .toList();
        }
    }
}
