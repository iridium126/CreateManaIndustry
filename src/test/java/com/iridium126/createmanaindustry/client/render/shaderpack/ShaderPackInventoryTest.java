package com.iridium126.createmanaindustry.client.render.shaderpack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ShaderPackInventoryTest {
    static Map<String,String> rawLayerSources(){
        return new HashMap<>(Map.of(
                "Lib/Settings.glsl","// settings",
                "Lib/GbufferData.glsl","// gbuffer",
                "composite.fsh","#version 330 core\nlayout(location = 0) out vec4 compositeOutput1;\nvoid main(){\nif(true){compositeOutput1=vec4(0);}\nelse {\nvec3 finalComposite=vec3(0);\ncompositeOutput1 = vec4(finalComposite, 0.0);\n}\n}\n"));
    }
    @Test void inventoriesCaptureHighBuffersDirectivesAndSameNameUpdates(@TempDir Path root)throws Exception{
        Files.createDirectories(root.resolve("program"));Path file=root.resolve("program/test.fsh");
        Files.writeString(file,"/* RENDERTARGETS: 0,18,19 */\nuniform sampler2D colortex16; // colortex31\n");
        var a=ShaderPackInventory.read(root);assertEquals(Set.of(0,16,18,19),a.colorBuffers());
        Files.writeString(file,"/* DRAWBUFFERS: 07 */\nuniform sampler2D colortex17;\n");
        var b=ShaderPackInventory.read(root);assertNotEquals(a.digest(),b.digest());assertEquals(Set.of(0,7,17),b.colorBuffers());
    }
    @Test void libraryStageExtensionsParticipateInInventoryAndDigest(@TempDir Path root)throws Exception{
        for(String extension:List.of("frag","vert","geom","comp","inc","h"))Files.writeString(root.resolve("library."+extension),"uniform sampler2D colortex20;\n");
        var before=ShaderPackInventory.read(root);assertEquals(6,before.sources().size());assertEquals(Set.of(20),before.colorBuffers());
        Files.writeString(root.resolve("library.frag"),"uniform sampler2D colortex21;\n");
        var after=ShaderPackInventory.read(root);assertNotEquals(before.digest(),after.digest());assertEquals(Set.of(20,21),after.colorBuffers());
    }
}
