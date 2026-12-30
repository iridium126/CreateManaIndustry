import com.iridium126.createmanaindustry.client.particles.shaderpack.GhostDepthShader;
import com.iridium126.createmanaindustry.client.particles.shaderpack.GhostDepthSnapshot;
import com.iridium126.createmanaindustry.client.particles.shaderpack.ModelShaderOptimization;
import net.irisshaders.iris.gl.blending.AlphaTest;
import java.nio.file.*;
import java.util.*;
import static org.lwjgl.opengl.GL45C.*;

/** Pair Ghost draws on the corrected atlas. Compare all color and depth words outside timers. */
final class StormGhostProbe {
    private static final int UNIT = 28; // Free in the offscreen fixture.
    private static void bind(GhostDepthSnapshot snapshot) {
        int texture = snapshot.capture();
        if (texture == 0) throw new AssertionError("Snapshot unavailable");
        glBindTextureUnit(UNIT, texture);
    }

    private static void opaque(ModelMergeProductionFixture f, ModelMergeGpuValidation.Target t,
                               int[] original, int depthFunc) {
        StormFragmentProbe.reset(t);
        glDepthFunc(depthFunc);
        StormFragmentProbe.draw(f, original[0], 0);
        StormFragmentProbe.draw(f, original[1], 1);
    }

    static void run(Path root, ModelMergeProductionFixture f, ModelMergeGpuValidation.Target t, int[] original,
                    ModelShaderOptimization.Stages body, AlphaTest alpha, String label) throws Exception {
        var patch = GhostDepthShader.prepare(body);
        var output = root.resolve(label+".csv");
        if (patch == null) {
            Files.writeString(output, "sample,mode,ns\n");
            System.out.println("Skipped guard "+root);
            return;
        }
        glTextureParameteri(t.depth, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        var src = ModelMergeGpuValidation.transform(patch, alpha, "probe-2");
        int guarded = ModelMaterialGpuValidation.link(src, "ghost-guard", root);
        try (var snapshot = new GhostDepthSnapshot()) {
            f.bind(guarded, false);
            for (String u : List.of("atlasSize","gtextureSize"))
                glUniform2i(glGetUniformLocation(guarded,u), StormFragmentProbe.AW, StormFragmentProbe.AH);
            int sampler = glGetUniformLocation(guarded, GhostDepthShader.SAMPLER);
            int enabled = glGetUniformLocation(guarded, "cmi_GhostCull");
            if (sampler < 0 || enabled < 0) throw new AssertionError("Missing depth guard");
            glUniform1i(sampler, UNIT);
            glUniform1i(enabled, 1);
            StormFragmentProbe.check("setup");
            for (int func : new int[]{GL_LESS, GL_LEQUAL}) {
                opaque(f,t,original,func);
                StormFragmentProbe.draw(f,original[2],2);
                int[][] before = t.read();
                opaque(f,t,original,func);
                bind(snapshot);
                StormFragmentProbe.draw(f,guarded,2);
                ModelMergeGpuValidation.compare(before,t.read(),t,label);
            }
            glDepthFunc(GL_GREATER);
            if (snapshot.capture()!=0) throw new AssertionError("Unsupported depth function accepted");
            StormFragmentProbe.check("compare");
            var random = new Random(1324);
            var lines = new ArrayList<String>();
            lines.add("sample,mode,ns");
            for (int i=-10;i<Integer.getInteger("cmi.draw.samples",36);i++) {
                boolean first = random.nextBoolean();
                for (boolean guard : new boolean[]{first,!first}) {
                    opaque(f,t,original,GL_LESS);
                    long ns = StormFragmentProbe.query(GL_TIME_ELAPSED,()->{
                        if (guard) bind(snapshot);
                        StormFragmentProbe.draw(f,guard ? guarded : original[2],2);
                    });
                    if (i>=0) lines.add(i+","+(guard ? "guard" : "native")+","+ns);
                }
            }
            StormFragmentProbe.check("ghost");
            Files.write(output,lines);
        } finally {
            glDeleteProgram(guarded);
        }
    }
}
