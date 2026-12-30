package com.iridium126.createmanaindustry.client.particles.shaderpack;

import java.util.regex.Pattern;
import org.lwjgl.opengl.GL;
import static org.lwjgl.opengl.GL45C.*;
import static org.lwjgl.opengl.KHRShaderSubgroup.*;

/** Optional, side-effect-free Ghost only. Drop entire derivative quads, never single lanes. */
public final class GhostDepthShader {
    private GhostDepthShader() {}
    public static final String SAMPLER = "cmi_GhostDepth";
    private static final Pattern UNSAFE = Pattern.compile(
            "\\b(?:gl_FragDepth\\w*|gl_Sample\\w*|early_fragment_tests|buffer|\\w*image\\w*|atomic\\w*|"
            + "subgroup\\w*|\\w*Invocations\\w*|origin_upper_left|pixel_center_integer|cmi_Ghost\\w*)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MAIN = Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(?:void\\s*)?\\)\\s*\\{");
    private static final String EXTENSIONS = """
            #extension GL_KHR_shader_subgroup_quad : require
            #extension GL_ARB_ES3_1_compatibility : enable
            """;
    private static final String GUARD = """
            uniform sampler2D cmi_GhostDepth;
            uniform bool cmi_GhostCull;
            void main() {
              if (cmi_GhostCull) {
                bool cmi_GhostBehind = gl_HelperInvocation ||
                    gl_FragCoord.z > texelFetch(cmi_GhostDepth, ivec2(gl_FragCoord.xy), 0).r + 0.00000025;
                bool cmi_GhostA = subgroupQuadBroadcast(cmi_GhostBehind, 0u);
                bool cmi_GhostB = subgroupQuadBroadcast(cmi_GhostBehind, 1u);
                bool cmi_GhostC = subgroupQuadBroadcast(cmi_GhostBehind, 2u);
                bool cmi_GhostD = subgroupQuadBroadcast(cmi_GhostBehind, 3u);
                if (cmi_GhostA && cmi_GhostB && cmi_GhostC && cmi_GhostD) discard;
              }
            """;

    public static ModelShaderOptimization.Stages prepare(ModelShaderOptimization.Stages stages) {
        if (stages.geometry()!=null || stages.tessControl()!=null || stages.tessEval()!=null) return null;
        String source = stages.fragment();
        if (source == null || UNSAFE.matcher(source).find() ||
                (!source.contains("discard") && !source.contains("shadowtex"))) return null;
        if (!GL.getCapabilities().GL_KHR_shader_subgroup ||
                (glGetInteger(GL_SUBGROUP_SUPPORTED_STAGES_KHR) & GL_FRAGMENT_SHADER_BIT)==0 ||
                (glGetInteger(GL_SUBGROUP_SUPPORTED_FEATURES_KHR) & GL_SUBGROUP_FEATURE_QUAD_BIT_KHR)==0) return null;
        var main = MAIN.matcher(source);
        int version = source.indexOf("#version");
        int end = source.indexOf('\n',version)+1;
        if (version<0 || end==0 || !main.find() || main.start()<end) return null;
        String patched = source.substring(0,end)+EXTENSIONS+source.substring(end,main.start())+
                GUARD+source.substring(main.end());
        return new ModelShaderOptimization.Stages(stages.vertex(),null,null,null,patched);
    }
}
