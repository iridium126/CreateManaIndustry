package com.iridium126.createmanaindustry.client.particles.shaderpack;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The depth verdict decides whether the MODEL shading-rate scope may open for a pack. */
class EntityFragmentDepthTest {
    @Test
    void everyFormOfAssignmentCounts() {
        assertTrue(ShaderPackProgramCompiler.writesFragmentDepth("void main() { gl_FragDepth = gl_FragCoord.z; }"));
        assertTrue(ShaderPackProgramCompiler.writesFragmentDepth("void main() { gl_FragDepth=0.5; }"));
        assertTrue(ShaderPackProgramCompiler.writesFragmentDepth("void main() { gl_FragDepth += 0.001; }"));
        assertTrue(ShaderPackProgramCompiler.writesFragmentDepth("void main() {\n    if (dist > far)\n        gl_FragDepth = dist;\n}"));
    }

    @Test
    void mentionsThatCannotWriteDoNotCount() {
        assertFalse(ShaderPackProgramCompiler.writesFragmentDepth("void main() { if (gl_FragDepth == 1.0) discard; }"));
        assertFalse(ShaderPackProgramCompiler.writesFragmentDepth("void main() { if (gl_FragDepth  !=  1.0) discard; }"));
        // Photon's global.glsl carries directives inside /* */; a commented write is still only a comment.
        assertFalse(ShaderPackProgramCompiler.writesFragmentDepth("/* #version 120\n   gl_FragDepth = 0.0; */\nvoid main() {}"));
        assertFalse(ShaderPackProgramCompiler.writesFragmentDepth("void main() {\n    // gl_FragDepth = 0.0;\n}"));
        assertFalse(ShaderPackProgramCompiler.writesFragmentDepth("void main() { /* gl_FragDepth = 0.0; */ discard; }"));
        assertFalse(ShaderPackProgramCompiler.writesFragmentDepth("void main() {}"));
    }
}
