package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Native scene contracts recognized by composed source-structure rules. Family identity, buffer
 * index, gamma, composite entry and entry index are derived from the matched sources instead of
 * being listed per pack. The structural family guard is evaluated first so packs without a given
 * family skip its source scans entirely.
 */
final class SceneRules {
    private SceneRules() {}

    record Rule(String family, String id, int priority, String readPattern, String operationPattern,
            boolean alphaBlendEncoding, boolean hdr, boolean linearRadiance, WorldEffectContract effects,
            StructureRule structure) {
        NativeSceneContract contract(Bindings bindings) {
            int buffer = bindings.integer("buffer");
            return new NativeSceneContract(family, id, buffer, bindings.integer("index"), bindings.text("reader"),
                    readPattern.replace("{buffer}", Integer.toString(buffer)), operationPattern,
                    bindings.number("gamma"), alphaBlendEncoding, hdr, effects, linearRadiance);
        }
    }

    private static final String READ_FN = "(?:texelFetch|texture2DLod|texture2D|textureLod|texture|stex)";
    private static final String READ_TEMPLATE = READ_FN + "\\s*\\(\\s*colortex{buffer}\\b";
    private static final String POW_OPERATION =
            "([A-Za-z_]\\w*)(?:\\s*\\.\\s*rgb)?\\s*=\\s*pow\\s*\\(\\s*\\1(?:\\s*\\.\\s*rgb)?\\s*,\\s*vec3\\s*\\(\\s*[0-9]+(?:\\.[0-9]+)?\\s*\\)\\s*\\)";
    private static final SourcePattern POWER_SHAPE = SourcePattern.of(
            "(?:vec[34]\\s+)?([A-Za-z_]\\w*)\\s*=\\s*" + READ_FN
                    + "\\s*\\(\\s*colortex(\\d+)\\b[\\s\\S]*?\\b\\1(?:\\s*\\.\\s*rgb)?\\s*=\\s*pow\\s*\\(\\s*\\1"
                    + "(?:\\s*\\.\\s*rgb)?\\s*,\\s*vec3\\s*\\(\\s*([0-9]+(?:\\.[0-9]+)?)\\s*\\)\\s*\\)",
            "lhs", "buffer", "gamma");
    private static final SourcePattern COMPOSITE_DEFINE = SourcePattern.of("#define\\s+COMPOSITE\\b");
    private static final SourcePattern FRAGDATA0 = SourcePattern.of("gl_FragData\\s*\\[\\s*0\\s*]");
    private static final SourcePattern ALBEDO_SOURCE = SourcePattern.of(
            "uniform\\s+sampler2D\\s+colortex(\\d+)\\s*;[\\s\\S]*?vec3\\s+getAlbedo\\s*\\(", "buffer");
    private static final Pattern TM_REINHARD_SQRT = Pattern.compile("tm_reinhard_sqrt\\s*\\(");
    private static final Pattern GAMMA_INV = Pattern.compile("gamma_inv\\s*\\(");

    private static final WorldEffectContract ITERATION_RP_EFFECTS = new WorldEffectContract(
            WorldEffectContract.Exposure.NONE, new WorldEffectContract.Radiance(0.10f, 0.025f, 0.035f, 0.50f));
    private static final WorldEffectContract SUNDIAL_EFFECTS = new WorldEffectContract(
            new WorldEffectContract.Exposure(2, -1, 0, 0, 1f, 0.2f, 0.125f, 64f, "EXPOSURE_VALUE", 0f),
            WorldEffectContract.Radiance.UNITY);

    static final List<Rule> ALL = List.of(
            new Rule("photon", "layered-linear", 0,
                    "(?:vec[34]\\s+)?[A-Za-z_]\\w*\\s*=\\s*texture\\s*\\(\\s*colortex{buffer}\\b",
                    "\\b[A-Za-z_]\\w*\\s*=\\s*blend_layers_with_fog\\s*\\(",
                    false, false, false, WorldEffectContract.IDENTITY,
                    StructureRule.all(
                            StructureRule.family(ShaderPackFamily.PHOTON),
                            StructureRule.locate("reader",
                                    StructureRule.FilePattern.of("(?:vec[34]\\s+)?([A-Za-z_]\\w*)\\s*=\\s*texture\\s*\\(\\s*colortex(\\d+)\\b[\\s\\S]*?\\b\\1\\s*=\\s*blend_layers_with_fog\\s*\\(", "lhs", "buffer")),
                            StructureRule.entryOf("reader", "entry", "index"),
                            StructureRule.bind("gamma", "1"))),
            new Rule("complementary", "forward-power", 0, READ_TEMPLATE, POW_OPERATION,
                    false, false, false, WorldEffectContract.IDENTITY,
                    StructureRule.all(
                            StructureRule.family(ShaderPackFamily.COMPLEMENTARY),
                            StructureRule.locate("reader", (view, entry) -> {
                                String composite = view.preferredCompositeEntry(entry.path());
                                return composite != null && !definesComposite(view, composite);
                            }, new StructureRule.FilePattern(POWER_SHAPE)),
                            StructureRule.entryOf("reader", "entry", "index"))),
            new Rule("complementary", "rethinking-forward-power", 1, READ_TEMPLATE, POW_OPERATION,
                    false, false, false, WorldEffectContract.IDENTITY,
                    StructureRule.all(
                            StructureRule.family(ShaderPackFamily.COMPLEMENTARY),
                            StructureRule.locate("reader", (view, entry) -> {
                                String composite = view.preferredCompositeEntry(entry.path());
                                return composite != null && definesComposite(view, composite);
                            }, new StructureRule.FilePattern(POWER_SHAPE),
                                    new StructureRule.FilePattern(FRAGDATA0)),
                            StructureRule.entryOf("reader", "entry", "index"))),
            new Rule("bsl", "forward-alpha-blend", 0,
                    "(?:vec[34]\\s+)?[A-Za-z_]\\w*\\s*=\\s*texture2D\\s*\\(\\s*colortex{buffer}\\b",
                    "gl_FragData\\s*\\[\\s*0\\s*]\\s*=\\s*[A-Za-z_]\\w*\\s*;",
                    true, false, false, WorldEffectContract.IDENTITY,
                    StructureRule.all(
                            StructureRule.family(ShaderPackFamily.BSL),
                            StructureRule.locate("reader", (view, entry) -> {
                                String composite = view.preferredCompositeEntry(entry.path());
                                return composite != null && SourceView.compositeIndex(composite) == 0;
                            },
                                    StructureRule.FilePattern.of("(?:vec[34]\\s+)?([A-Za-z_]\\w*)\\s*=\\s*texture2D\\s*\\(\\s*colortex(\\d+)\\b[\\s\\S]*?gl_FragData\\s*\\[\\s*0\\s*]\\s*=\\s*\\1\\s*;", "lhs", "buffer")),
                            StructureRule.entryOf("reader", "entry", "index"),
                            StructureRule.fileContains("program/gbuffers_terrain.glsl",
                                    "albedo\\.rgb\\s*=\\s*sqrt\\s*\\(\\s*max\\s*\\(\\s*albedo\\.rgb"),
                            StructureRule.bind("gamma", "2"))),
            new Rule("solas", "forward-lighting-power", 0, READ_TEMPLATE, POW_OPERATION,
                    false, false, false, WorldEffectContract.IDENTITY,
                    StructureRule.all(
                            StructureRule.family(ShaderPackFamily.SOLAS),
                            StructureRule.locate("reader", new StructureRule.FilePattern(POWER_SHAPE)),
                            StructureRule.entryOf("reader", "entry", "index"),
                            StructureRule.fileContains("lib/lighting/gbuffersLighting.glsl",
                                    "albedo\\.rgb\\s*=\\s*pow\\s*\\(\\s*max\\s*\\(\\s*finalColor"))),
            new Rule("sildur", "deferred-four-power", 0, READ_TEMPLATE, POW_OPERATION,
                    false, false, false, WorldEffectContract.IDENTITY,
                    StructureRule.all(
                            StructureRule.family(ShaderPackFamily.SILDUR),
                            StructureRule.locate("reader", (view, entry) -> view.preferredCompositeEntry(entry.path()) != null,
                                    new StructureRule.FilePattern(POWER_SHAPE)),
                            StructureRule.entryOf("reader", "entry", "index"),
                            StructureRule.where((view, bindings) -> draws(view, "deferred1.fsh", 4)
                                    && draws(view, "composite1.fsh", 4)))),
            new Rule("sundial-lite", "deferred-hdr-lut", 0,
                    "textureLod\\s*\\(\\s*colortex{buffer}\\b",
                    "return\\s+color\\s*\\*\\s*pow\\s*\\(\\s*averageBrightness\\s*\\+\\s*1e-5\\s*,\\s*-\\s*(?:AVERAGE_EXPOSURE_STRENGTH|[0-9]+(?:\\.[0-9]+)?)\\s*\\)\\s*\\*\\s*0\\.2\\s*;",
                    false, true, false, SUNDIAL_EFFECTS,
                    StructureRule.all(
                            StructureRule.family(ShaderPackFamily.SUNDIAL_LITE),
                            StructureRule.locate("reader",
                                    StructureRule.FilePattern.of("vec3\\s+finalColor\\s*=\\s*(?:vec3\\s*\\(\\s*)?textureLod\\s*\\(\\s*colortex(\\d+)\\b", "buffer"),
                                    StructureRule.FilePattern.of("return\\s+color\\s*\\*\\s*pow\\s*\\(\\s*averageBrightness\\s*\\+\\s*1e-5\\s*,\\s*-\\s*(?:AVERAGE_EXPOSURE_STRENGTH|[0-9]+(?:\\.[0-9]+)?)\\s*\\)\\s*\\*\\s*0\\.2\\s*;")),
                            StructureRule.entryOf("reader", "entry", "index"),
                            StructureRule.where((view, bindings) -> SourcePattern.of(
                                    "const\\s+int\\s+colortex" + bindings.text("buffer") + "Format\\s*=\\s*RGBA16F\\s*;")
                                    .matches(view.raw("programs/composite/Composite13.frag"))),
                            StructureRule.fileRaw("shaders.properties",
                                    "(?m)^\\s*texture\\.composite\\.colortex7\\s*=[^\\r\\n]*AtmosphereTransmittance\\.bin\\s+TEXTURE_2D\\s+RGB16\\b"),
                            StructureRule.bind("gamma", "1"))),
            new Rule("iteration-rp", "iteration-rp-linear", 0,
                    "texelFetch\\s*\\(\\s*colortex{buffer}\\b",
                    "framebuffer_mainOutput\\s*=\\s*vec4\\s*\\(\\s*max\\(color",
                    false, false, true, ITERATION_RP_EFFECTS,
                    StructureRule.all(
                            StructureRule.family(ShaderPackFamily.ITERATION_RP),
                            StructureRule.locate("settings",
                                    StructureRule.FilePattern.of("FBTEX_MAIN_OUTPUT\\s+colortex(\\d+)\\b", "buffer")),
                            StructureRule.locate("reader",
                                    StructureRule.FilePattern.of("(?:vec[34]\\s+)?([A-Za-z_]\\w*)\\s*=\\s*texelFetch\\s*\\(\\s*FBTEX_MAIN_OUTPUT\\b[\\s\\S]*?framebuffer_mainOutput\\s*=\\s*vec4\\s*\\(\\s*max\\(\\s*\\1\\b", "lhs")),
                            StructureRule.entryOf("reader", "entry", "index"),
                            StructureRule.where((view, bindings) -> {
                                int buffer = Integer.parseInt(bindings.text("buffer"));
                                String reader = bindings.text("reader");
                                return draws(view, reader, buffer)
                                        && SourcePattern.of("texelFetch\\s*\\(\\s*FBTEX_MAIN_OUTPUT\\b").matches(view.code(reader))
                                        && SourcePattern.of("FBTEX_MAIN_OUTPUT\\s+colortex" + buffer + "\\b")
                                                .matches(view.code("Lib/Settings.glsl"))
                                        && SourcePattern.of("colortex" + buffer + "Format\\s*=\\s*RGBA16F")
                                                .matches(view.raw("Lib/Programs/Composite/Soild_FS.glsl"));
                            }),
                            StructureRule.bind("gamma", "1"))),
            new Rule("makeup", "makeup-linear", 0,
                    "(?:vec[34]\\s+)?[A-Za-z_]\\w*\\s*=\\s*texture2DLod\\s*\\(\\s*colortex{buffer}\\b",
                    "gl_FragData\\s*\\[\\s*0\\s*]\\s*=\\s*blockColor\\b",
                    false, false, false, WorldEffectContract.IDENTITY,
                    StructureRule.all(
                            StructureRule.family(ShaderPackFamily.MAKEUP),
                            StructureRule.locate("reader", (view, entry) -> {
                                String composite = view.preferredCompositeEntry(entry.path());
                                return composite != null && SourceView.compositeIndex(composite) == 0;
                            },
                                    StructureRule.FilePattern.of("(?:vec[34]\\s+)?([A-Za-z_]\\w*)\\s*=\\s*texture2DLod\\s*\\(\\s*colortex(\\d+)\\b[\\s\\S]*?gl_FragData\\s*\\[\\s*0\\s*]\\s*=\\s*\\1\\b", "lhs", "buffer")),
                            StructureRule.entryOf("reader", "entry", "index"),
                            StructureRule.where((view, bindings) -> samplerDeclared(view, bindings)),
                            StructureRule.fileContains("common/final_fragment.glsl",
                                    "blockColor\\s*\\*=\\s*vec3\\s*\\(\\s*exposure\\s*\\)"),
                            StructureRule.fileContains("common/final_fragment.glsl",
                                    "custom_sigmoid\\s*\\(\\s*blockColor\\s*\\)"),
                            StructureRule.bind("gamma", "1"))),
            new Rule("kappa", "kappa-linear-grading", 0,
                    "(?:stex|texture)\\s*\\(\\s*colortex{buffer}\\b",
                    "sceneLDR\\s*=\\s*tonemapOperator\\s*\\(\\s*sceneHDR\\s*\\)",
                    false, false, false, WorldEffectContract.IDENTITY,
                    StructureRule.all(
                            StructureRule.family(ShaderPackFamily.KAPPA),
                            StructureRule.locate("reader",
                                    StructureRule.FilePattern.of("(?:vec[34]\\s+)?([A-Za-z_]\\w*)\\s*=\\s*(?:stex|texture)\\s*\\(\\s*colortex(\\d+)\\b[\\s\\S]*?sceneLDR\\s*=\\s*tonemapOperator\\s*\\(\\s*\\1\\s*\\)", "lhs", "buffer")),
                            StructureRule.entryOf("reader", "entry", "index"),
                            StructureRule.fileContains("program/deferred/accumulate.fsh", "colorHistorySampler"),
                            StructureRule.bind("gamma", "1"))),
            new Rule("vanilla-plus", "vanilla-plus-linear-grading", 0,
                    "(?:stex|texture)\\s*\\(\\s*colortex{buffer}\\b",
                    "sceneLDR\\s*=\\s*tonemapReinhard\\s*\\(\\s*sceneHDR\\s*\\)",
                    false, false, false, WorldEffectContract.IDENTITY,
                    StructureRule.all(
                            StructureRule.family(ShaderPackFamily.VANILLA_PLUS),
                            StructureRule.locate("reader",
                                    StructureRule.FilePattern.of("(?:vec[34]\\s+)?([A-Za-z_]\\w*)\\s*=\\s*(?:stex|texture)\\s*\\(\\s*colortex(\\d+)\\b[\\s\\S]*?sceneLDR\\s*=\\s*tonemapReinhard\\s*\\(\\s*\\1\\s*\\)", "lhs", "buffer")),
                            StructureRule.entryOf("reader", "entry", "index"),
                            StructureRule.fileContains("program/deferred/skyboxApply.fsh", "sceneColor"),
                            StructureRule.bind("gamma", "1"))),
            new Rule("drdestens", "drdestens-linear", 0,
                    "vec3\\s+color\\s*=\\s*getAlbedo\\s*\\(\\s*coord\\s*\\)",
                    "(?:tm_reinhard_sqrt|tm_unreal)\\s*\\(\\s*color\\b",
                    false, false, false, WorldEffectContract.IDENTITY,
                    StructureRule.all(
                            StructureRule.family(ShaderPackFamily.DRDESTENS),
                            StructureRule.locate("reader",
                                    StructureRule.FilePattern.of("vec3\\s+color\\s*=\\s*getAlbedo\\s*\\(\\s*coord\\s*\\)[\\s\\S]*?(?:tm_reinhard_sqrt|tm_unreal)\\s*\\(\\s*color\\b")),
                            StructureRule.locate("albedo", new StructureRule.FilePattern(ALBEDO_SOURCE)),
                            StructureRule.entryOf("reader", "entry", "index"),
                            StructureRule.where((view, bindings) -> TM_REINHARD_SQRT.matcher(view.code(bindings.text("reader"))).find()
                                    && GAMMA_INV.matcher(view.code(bindings.text("reader"))).find()),
                            StructureRule.bind("gamma", "1"))),
            new Rule("super-duper-vanilla", "sdv-linear-tonemap", 0,
                    "(?:vec[34]\\s+)?[A-Za-z_]\\w*\\s*=\\s*texelFetch\\s*\\(\\s*colortex{buffer}\\b",
                    "[A-Za-z_]\\w*\\s*=\\s*modifiedReinhardJodieExtended\\s*\\(",
                    false, false, false, WorldEffectContract.IDENTITY,
                    StructureRule.all(
                            StructureRule.family(ShaderPackFamily.SUPER_DUPER_VANILLA),
                            StructureRule.locate("reader",
                                    StructureRule.FilePattern.of("(?:vec[34]\\s+)?([A-Za-z_]\\w*)\\s*=\\s*texelFetch\\s*\\(\\s*colortex(\\d+)\\b[\\s\\S]*?\\b\\1\\s*=\\s*modifiedReinhardJodieExtended\\s*\\(", "lhs", "buffer")),
                            StructureRule.entryOf("reader", "entry", "index"),
                            StructureRule.where((view, bindings) -> samplerDeclared(view, bindings)),
                            StructureRule.bind("gamma", "1")))
    );

    private static boolean definesComposite(SourceView view, String entry) {
        return COMPOSITE_DEFINE.matches(view.code(entry));
    }

    private static boolean samplerDeclared(SourceView view, Bindings bindings) {
        int buffer = Integer.parseInt(bindings.text("buffer"));
        return SourcePattern.of("uniform\\s+sampler2D\\s+colortex" + buffer + "\\s*;")
                .matches(view.code(bindings.text("reader")));
    }

    private static boolean draws(SourceView view, String path, int buffer) {
        String raw = view.raw(path);
        if (raw.isEmpty()) return false;
        return SourcePattern.of("/\\*\\s*DRAWBUFFERS\\s*:\\s*" + buffer + "\\s*\\*/").matches(raw)
                || SourcePattern.of("/\\*\\s*RENDERTARGETS\\s*:\\s*" + buffer + "\\s*\\*/").matches(raw);
    }
}
