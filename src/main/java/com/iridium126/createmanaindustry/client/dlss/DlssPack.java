package com.iridium126.createmanaindustry.client.dlss;

import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackInventory;
import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderRecipe;
import com.iridium126.createmanaindustry.client.xessfg.XessFgPack;
import com.iridium126.createmanaindustry.client.xessfg.XessFgRules;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Source and scene-color contracts for the pass that normally accumulates scene history. */
public record DlssPack(String pass, int color, Encoding encoding, Map<String, String> sources) {
    public static final String RESOLVE = "cmi_DlssResolve";

    public enum Encoding {
        SDR(false, 1, 1), HDR(true, 1, 1),
        SILDUR(true, 1, 0.454f), SUNDIAL(false, 10, 1);

        public final boolean hdr;
        public final float scale, gamma;

        Encoding(boolean hdr, float scale, float gamma) {
            this.hdr = hdr;
            this.scale = scale;
            this.gamma = gamma;
        }
    }

    private record FileRecipe(String file, String declaration, List<ShaderRecipe.Step> steps) {
        FileRecipe(String file, ShaderRecipe.Step... steps) { this(file, "void main", List.of(steps)); }
        FileRecipe(String file, String declaration, ShaderRecipe.Step... steps) { this(file, declaration, List.of(steps)); }
    }

    private record FamilyRecipe(String id,String pass, int color, Encoding encoding, List<FileRecipe> edits) {
        FamilyRecipe(String pass,int color,Encoding encoding,List<FileRecipe> edits){this("default",pass,color,encoding,edits);}
    }

    private static final String PHOTON_TAA_END = "result = texelFetch(colortex0, texel, 0);\n#endif";
    private static final String PHOTON_TAA_START = "#ifdef TAA\n#ifndef LOD_MOD_ACTIVE\n    vec3 closest";

    /** Additional version/fork variants per XeSS family. */
    private static final Map<XessFgPack,List<FamilyRecipe>> EXTRA_RECIPES = Map.of();

    private static final Map<XessFgPack, FamilyRecipe> RECIPES = Map.of(
            XessFgPack.BLISS, new FamilyRecipe("composite6", 3, Encoding.HDR, List.of(
                    new FileRecipe("dimensions/composite5.fsh",
                            new ShaderRecipe.ReplaceLiteral("vec4 color = computeTAA(texcoord, hand);",
                                    "vec4 color = cmi_DlssResolve ? vec4(texture2D(colortex3, texcoord).rgb, 1.0) : computeTAA(texcoord, hand);")),
                    new FileRecipe("dimensions/composite5.vsh",
                            new ShaderRecipe.ReplaceLiteral("gl_Position.xy = (gl_Position.xy*0.5+0.5)*RENDER_SCALE*2.0-1.0;",
                                    "if (!cmi_DlssResolve) gl_Position.xy = (gl_Position.xy*0.5+0.5)*RENDER_SCALE*2.0-1.0;")))),
            XessFgPack.BSL, new FamilyRecipe("composite7", 1, Encoding.SDR, List.of(
                    new FileRecipe("program/composite7.glsl",
                            new ShaderRecipe.ReplaceLiteral("newTexCoord += offset / vec2(viewWidth, viewHeight);",
                                    "if (!cmi_DlssResolve) newTexCoord += offset / vec2(viewWidth, viewHeight);"),
                            new ShaderRecipe.ReplaceLiteral("prev = TemporalAA(color, prev.r);",
                                    "if (!cmi_DlssResolve) prev = TemporalAA(color, prev.r);")))),
            XessFgPack.COMPLEMENTARY, new FamilyRecipe("composite6", 3, Encoding.SDR, List.of(
                    new FileRecipe("program/composite6.glsl",
                            new ShaderRecipe.ReplaceLiteral("DoTAA(color, temp, z1);",
                                    "if (!cmi_DlssResolve) DoTAA(color, temp, z1);")))),
            XessFgPack.ITERATION, new FamilyRecipe("composite7", 1, Encoding.SDR, List.of(
                    new FileRecipe("Lib/BasicFounctions/TAA.glsl",
                            new ShaderRecipe.ReplaceLiteral("taa = TemporalReprojection(texCoord, velocity, depth);",
                                    "taa = cmi_DlssResolve ? texelFetch(colortex1, texelCoord, 0) : TemporalReprojection(texCoord, velocity, depth);")),
                    new FileRecipe("Lib/BasicFounctions/TAA_Nether.glsl",
                            new ShaderRecipe.ReplaceLiteral("taa = TemporalReprojection(texCoord, velocity, depth, referenceDepth);",
                                    "if (cmi_DlssResolve) { taa = texelFetch(colortex1, texelCoord, 0); referenceDepth = taa.a; }"
                                            + " else taa = TemporalReprojection(texCoord, velocity, depth, referenceDepth);")))),
            XessFgPack.ITERATION_RP, new FamilyRecipe("composite65", 6, Encoding.HDR, List.of(
                    new FileRecipe("Lib/Programs/Composite/TAA.glsl",
                            new ShaderRecipe.RequireContains("framebuffer_mainTemporal = taa;"),
                            new ShaderRecipe.RequireContains("vec4 taa = texelFetch(FBTEX_MAIN_OUTPUT, texelCoord, 0);"),
                            new ShaderRecipe.ReplaceLiteral("void main(){", "void main(){" + """

                                    if (cmi_DlssResolve) {
                                        vec4 resolved = texelFetch(FBTEX_MAIN_OUTPUT, texelCoord, 0);
                                        #ifdef DIMENSION_NETHER
                                        resolved.a = Pack2xU16_to_F32(saturate(vec2(resolved.a / 1024.0, 0.0)));
                                        #endif
                                        framebuffer_mainTemporal = resolved;
                                        return;
                                    }
                                    """)))),
            XessFgPack.PHOTON, new FamilyRecipe("composite4", 0, Encoding.HDR, List.of(
                    new FileRecipe("program/c4_taa_exposure.fsh",
                            new ShaderRecipe.ReplaceLiteral(PHOTON_TAA_END, PHOTON_TAA_END + "\n    }"),
                            new ShaderRecipe.ReplaceLiteral(PHOTON_TAA_START,
                                    "if (cmi_DlssResolve) {\n        result = texelFetch(colortex0, ivec2(gl_FragCoord.xy), 0);\n    } else {\n" + PHOTON_TAA_START),
                            new ShaderRecipe.ReplaceLiteral("ivec2 texel = ivec2(gl_FragCoord.xy * taau_render_scale);",
                                    "ivec2 texel = ivec2(gl_FragCoord.xy * (cmi_DlssResolve ? 1.0 : taau_render_scale));")),
                    new FileRecipe("program/c4_taa_exposure.vsh", "void build_histogram",
                            new ShaderRecipe.ReplaceLiteral("coord * taau_render_scale, lod",
                                    "coord * (cmi_DlssResolve ? 1.0 : taau_render_scale), lod"),
                            new ShaderRecipe.ReplaceLiteral("0.5 * taau_render_scale), int(lod)",
                                    "0.5 * (cmi_DlssResolve ? 1.0 : taau_render_scale)), int(lod)")))),
            XessFgPack.SILDUR, new FamilyRecipe("composite2", 4, Encoding.SILDUR, List.of(
                    new FileRecipe("composite2.fsh",
                            new ShaderRecipe.ReplaceLiteral("buffer7.rgb = funTAA(sky);",
                                    "if (!cmi_DlssResolve) buffer7.rgb = funTAA(sky);")),
                    new FileRecipe("world-1/composite2.fsh",
                            new ShaderRecipe.ReplaceLiteral("buffer7.rgb = funTAA(sky);",
                                    "if (!cmi_DlssResolve) buffer7.rgb = funTAA(sky);")),
                    new FileRecipe("world1/composite2.fsh",
                            new ShaderRecipe.ReplaceLiteral("buffer7.rgb = funTAA(sky);",
                                    "if (!cmi_DlssResolve) buffer7.rgb = funTAA(sky);")))),
            XessFgPack.SOLAS, new FamilyRecipe("composite15", 1, Encoding.SDR, List.of(
                    new FileRecipe("programs/composite15.glsl",
                            new ShaderRecipe.ReplaceLiteral("previousColor = TemporalAA(color, previousColor.r, z1);",
                                    "if (!cmi_DlssResolve) previousColor = TemporalAA(color, previousColor.r, z1);")))),
            XessFgPack.SUNDIAL, new FamilyRecipe("composite9", 3, Encoding.SUNDIAL, List.of(
                    new FileRecipe("programs/composite/Composite9.frag",
                            new ShaderRecipe.ReplaceLiteral("solidColor = temporalAntiAliasing(texcoord, texel, velocity.st, solidColor, velocity.w);",
                                    "if (!cmi_DlssResolve) solidColor = temporalAntiAliasing(texcoord, texel, velocity.st, solidColor, velocity.w);")))));

    public record Detection(DlssPack pack,XessFgPack family,String reason) {}

    public static Detection inspect(ShaderPackInventory inventory, XessFgPack family) {
        if (family == null) return inspectWithoutIdentity(inventory);
        return inspect(inventory,family,family);
    }

    public static Detection inspectWithoutIdentity(ShaderPackInventory inventory) {
        var successes = new java.util.ArrayList<Detection>();
        for (var candidate : XessFgRules.identities()) {
            var result = inspect(inventory, candidate, candidate);
            if (result.pack() != null) successes.add(result);
        }
        if (successes.size() == 1) return successes.getFirst();
        if (successes.size() > 1)
            return new Detection(null, null, "ambiguous DLSS source recipes: "
                    + successes.stream().map(result -> result.family().name()).toList());
        return new Detection(null, null, "no unambiguous XeSS source identity and no complete DLSS recipe");
    }

    private static Detection inspect(ShaderPackInventory inventory, XessFgPack family, XessFgPack identity) {
        var recipes = new java.util.ArrayList<FamilyRecipe>();
        var base = RECIPES.get(family);
        if (base != null) recipes.add(base);
        recipes.addAll(EXTRA_RECIPES.getOrDefault(family,List.of()));
        if (recipes.isEmpty()) return new Detection(null,null,"no DLSS source recipe for "+family);
        Detection success = null;
        String firstFailure = null;
        for (var recipe:recipes) {
            var result = tryRecipe(inventory,recipe,identity);
            if (result.pack()!=null) {
                if (success!=null) return new Detection(null,null,"ambiguous DLSS source recipes for "+family);
                success=result;
            } else if (firstFailure==null) firstFailure=result.reason();
        }
        return success!=null?success:new Detection(null,null,firstFailure);
    }

    private static Detection tryRecipe(ShaderPackInventory inventory, FamilyRecipe recipe, XessFgPack identity) {
        var edits = new HashMap<String, String>();
        try {
            for (var edit : recipe.edits()) {
                String source = inventory.source(edit.file()).replace("\r\n", "\n");
                if (source.isEmpty()) return new Detection(null,null,"disabled: missing "+edit.file());
                String changed = source;
                for (int index=0; index<edit.steps().size(); index++) {
                    try {
                        changed = ShaderRecipe.apply(edit.steps().get(index), changed);
                    } catch (RuntimeException failure) {
                        return new Detection(null,null,"disabled: "+edit.file()+" step "+(index+1)+" ("
                                +edit.steps().get(index)+"): "+failure.getMessage());
                    }
                }
                changed = ShaderRecipe.apply(new ShaderRecipe.InjectBefore(edit.declaration(), "uniform bool " + RESOLVE + ";\n"), changed);
                edits.put(edit.file(), changed);
            }
        } catch (RuntimeException failure) {
            return new Detection(null,null,"disabled: "+failure.getMessage());
        }
        String variant="default".equals(recipe.id())?"":" ["+recipe.id()+"]";
        return new Detection(new DlssPack(recipe.pass(), recipe.color(), recipe.encoding(), Map.copyOf(edits)),
                identity,"complete source recipe at "+recipe.pass()+variant);
    }

    public static DlssPack detect(ShaderPackInventory inventory, XessFgPack family) {
        return inspect(inventory,family).pack();
    }
    public String transform(String file, String source) {
        return sources.getOrDefault(ShaderPackInventory.normalize(file), source);
    }
}
