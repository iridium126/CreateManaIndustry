package com.iridium126.createmanaindustry.client.particles.shaderpack;

import com.iridium126.createmanaindustry.client.particles.shaderpack.ModelShaderOptimization.Stages;

/** Narrow specializations for the merged, preprocessed material interface only. */
public final class StormMaterialInputs {
    private StormMaterialInputs() {}

    public static boolean supported(String pack) {
        return MaterialRules.declaredSupported(pack);
    }

    public static final int TILE_MIN_MEMBERS = 32_768;

    public static boolean tileBodies(String pack) {
        return MaterialRules.declaredTileBodies(pack);
    }

    /** Keep pack-local reads in the vertex stage, remove only a proven white interface. */
    public static Stages neutralColor(Stages source, String pack) {
        if (!supported(pack)) return source;
        return neutralColor(source);
    }

    /** Recognizes the tint varying from the effective stages; no pack identity lookup is involved. */
    public static Stages neutralColor(Stages source) {
        if (source.vertex() == null || source.fragment() == null) return source;
        var tint = MaterialRules.tintVariable(source);
        return tint.map(variable -> neutralize(source, variable)).orElse(source);
    }

    private static Stages neutralize(Stages source, String tint) {
        String v = source.vertex(), f = source.fragment();
        if (!v.contains("flat out float cmi_Hit;")) return source;
        String decl = "vec4 " + tint + ";";
        String out = (v.contains("varying " + decl) ? "varying " : "out ") + decl;
        String in = (f.contains("varying " + decl) ? "varying " : "in ") + decl;
        if (!v.contains(out) || !f.contains(in) || !v.contains(tint + " = cmi_Tint;")) return source;
        String code = v.replaceAll("\\s+", "").replaceAll("(?<=\\d)f\\b", "");
        if (!code.contains("constvec3baseTint=vec3(1.0);")) return source;
        String rest = code.replace("vec4cmi_Tint;", "").replace("cmi_Tint=vec4(1);", "")
                .replace("cmi_Tint=vec4(1.0);", "").replace("cmi_Tint=vec4(baseTint,1.0);", "")
                .replace(tint + "=cmi_Tint;", "").replace(tint + "=vec4(1.0);", "").replace(tint + ".a=1.0;", "");
        // Photon also has a local tint in the injector. Only the pack's writes
        // after that local scope can alter the outgoing value.
        String writes = v.substring(v.indexOf(tint + " = cmi_Tint;"))
                .replace(tint + " = cmi_Tint;", "")
                .replace(tint + " = vec4(1.0f);", "")
                .replace(tint + ".a = 1.0f;", "");
        if (rest.contains("cmi_Tint") || java.util.regex.Pattern.compile(
                "\\b" + tint + "(?:\\s*\\.\\s*\\w+)?\\s*[*/+\\-]?=(?!=)").matcher(writes).find())
            return source;
        // Only consume the wrapper emitted by prepare(), never a pack-defined overlay.
        if (!v.contains("void cmi_OverlayVertex()") || !f.contains("entityColor = vec4(cmi_Hit")) return source;
        v = v.replace(out, decl);
        f = f.replace(in, "const vec4 " + tint + " = vec4(1.0);");
        return new Stages(v, null, null, null, f);
    }

    /** Fail open if a future injector writes additional colors or changes the overlay ABI. */
    private static boolean redOnly(String vertex) {
        String code = vertex.replaceAll("\\s+", "").replaceAll("(?<=\\d)f\\b", "");
        String red = "entityColor=(!gone&&(p2.w>0.0||p3.y<=0.0))?vec4(1.0,0.0,0.0,77.0/255.0):vec4(0.0);";
        return code.contains(red) && !code.replace("outvec4entityColor;", "")
                .replace("entityColor=vec4(0);", "").replace(red, "").contains("entityColor");
    }

    public static Stages prepare(Stages source, boolean enabled) {
        return prepare(source, enabled, false);
    }

    public static Stages prepare(Stages source, boolean enabled, boolean flatHit) {
        if (!enabled || source.geometry() != null || source.tessControl() != null || source.tessEval() != null ||
                source.vertex() == null || source.fragment() == null) return source;
        String v = source.vertex(), f = source.fragment();
        if (v.contains("cmi_Hit") || f.contains("cmi_Hit") || v.contains("cmi_OverlayVertex")) return source;
        if (v.contains("out vec4 entityColor;") && f.contains("in vec4 entityColor;") &&
                f.contains("void main() {") && v.contains("void main() {") && redOnly(v)) {
            // Global initializers must never observe an uninitialized reconstructed overlay.
            String beforeMain = f.substring(0, f.indexOf("void main() {")).replace("in vec4 entityColor;", "");
            if (beforeMain.contains("entityColor")) return source;
            // All three vertices read the same instance. The only nonzero overlay is
            // red with alpha 77/255, so one non-interpolated flag identifies both values.
            String varying = flatHit ? "float cmi_Hit" : "vec2 cmi_HitRA";
            String qualifier = flatHit ? "flat " : "";
            String write = flatHit ? "cmi_Hit = entityColor.r;" : "cmi_HitRA = entityColor.ra;";
            String read = flatHit ? "cmi_Hit, 0.0, 0.0, cmi_Hit * (77.0/255.0)"
                                  : "cmi_HitRA.x, 0.0, 0.0, cmi_HitRA.y";
            v = v.replace("out vec4 entityColor;", qualifier + "out " + varying + ";\nvec4 entityColor;")
                    .replace("void main() {", "void cmi_OverlayVertex() {")
                    + "\nvoid main() { cmi_OverlayVertex(); " + write + " }\n";
            f = f.replace("in vec4 entityColor;", qualifier + "in " + varying + ";\nvec4 entityColor;")
                    .replace("void main() {", "void main() {\nentityColor = vec4(" + read + ");");
        }
        return v == source.vertex() && f == source.fragment() ? source : new Stages(v, null, null, null, f);
    }
}
