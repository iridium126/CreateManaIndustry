package com.iridium126.createmanaindustry.client.render.shaderpack;

import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderRecipe.*;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShaderRecipeTest {
    @Test void uniqueAnchorsIgnoreCommentsAndRejectDuplicates() {
        var source="// void main(){}\nint a = 1;\nvoid main(){ int b = 2; }";
        assertEquals("// void main(){}\nint a = 1;\nvoid main(){\nfirst int b = 2; }",ShaderRecipe.apply(new MainStart("first",false),source));
        assertEquals("// void main(){}\nint a = 1;\nvoid main(){\nfirst int b = 2; }",
                ShaderRecipe.apply(MainStart.first("first"),source));
        assertThrows(IllegalArgumentException.class,
                ()->ShaderRecipe.apply(new Before("void main\\s*\\(\\s*\\)\\s*\\{","x"),source+"\nvoid main(){ }"));
        assertThrows(IllegalArgumentException.class,
                ()->ShaderRecipe.apply(new ReplaceLiteral("int a","int c"),source+"\nint a = 3;"));
        assertThrows(IllegalArgumentException.class,
                ()->ShaderRecipe.apply(new ReplaceLiteral("absent","x"),source));
    }

    @Test void exactAndRegexReplacementRequireDeclaredCounts() {
        var source="float f(){ return a(1) + a(2); }";
        var replaced=ShaderRecipe.apply(new ReplaceAllRegex("a\\((\\d)\\)","b($1, factor)",2),source);
        assertEquals("float f(){ return b(1, factor) + b(2, factor); }",replaced);
        assertThrows(IllegalArgumentException.class,()->ShaderRecipe.apply(new ReplaceAllRegex("a\\((\\d)\\)","b($1)",1),source));
        var literal=ShaderRecipe.apply(new ReplaceAll("a(","b(",2),source);
        assertEquals("float f(){ return b(1) + b(2); }",literal);
        assertThrows(IllegalArgumentException.class,()->ShaderRecipe.apply(new ReplaceAll("a(","b(",1),source));
    }

    @Test void functionWrapParameterAndAppendPreserveStructure() {
        var source="float density(float x){ return x; }\nfloat v = density(1.0) + density(2.0);";
        var wrapped=ShaderRecipe.apply(new Wrap("density","return cmiStock_density(x)*m;"),source);
        assertTrue(wrapped.contains("cmiStock_density(float x){ return x; }"));
        assertTrue(wrapped.contains("float density(float x){\nreturn cmiStock_density(x)*m;\n}"));
        var parameterized=ShaderRecipe.apply(new Parameter("density","factor"),source);
        assertTrue(parameterized.contains("float density(float x,float factor){"));
        assertTrue(parameterized.contains("density(1.0,factor) + density(2.0,factor)"));
        var appended=ShaderRecipe.apply(new AppendAfterFunction(
                "float\\s+density\\s*\\(float\\s+x\\)\\s*\\{","float extra(){return 1.0;}\n"),source);
        assertTrue(appended.contains("}\nfloat extra(){return 1.0;}\n\nfloat v"));
        var prefixed=ShaderRecipe.apply(new Prefix("{{riftSources}}\nhead();\n"),source);
        assertTrue(prefixed.startsWith(RiftShaderSources.source()+"\nhead();\nfloat density"));
    }

    @Test void contextResolvesUniqueSuffixAndMasksScriptComments() {
        var inventory=ShaderPackInventory.of(Map.of(
                "lib/x/planarClouds.glsl","float f(){ return noise; }",
                "program/main.glsl","void main(){ f(); }"));
        var context=new ShaderRecipe.Context(inventory);
        context.apply(new FileEdit("?planarClouds.glsl",new Replace("noise","noise*2.0")));
        assertEquals("float f(){ return noise*2.0; }",context.edits().get("lib/x/planarClouds.glsl"));
        context.apply("/program/main.glsl",new InjectBefore("void main","uniform bool flag;\n"));
        assertEquals("uniform bool flag;\nvoid main(){ f(); }",context.edits().get("program/main.glsl"));
        assertThrows(IllegalArgumentException.class,()->new ShaderRecipe.Context(inventory).apply(new FileEdit("?absent.glsl",new Replace("a","b"))));
        assertThrows(IllegalArgumentException.class,()->new ShaderRecipe.Context(inventory).apply(new FileEdit("missing.glsl",new Replace("a","b"))));
    }
}
