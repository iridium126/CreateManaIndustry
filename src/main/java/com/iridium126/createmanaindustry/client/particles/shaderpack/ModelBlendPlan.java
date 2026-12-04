package com.iridium126.createmanaindustry.client.particles.shaderpack;

import java.util.ArrayList;
import java.util.List;
import net.irisshaders.iris.gl.blending.BlendMode;
import net.irisshaders.iris.gl.blending.BlendModeOverride;
import net.irisshaders.iris.gl.blending.BufferBlendInformation;
import net.irisshaders.iris.shaderpack.properties.ProgramDirectives;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL40;

/** Encoded MRT attachments must keep the pack's native blend/overwrite contract. */
public record ModelBlendPlan(boolean nativeAttachments, List<BufferBlendInformation> drawSlots) {
    public static final ModelBlendPlan LEGACY = new ModelBlendPlan(false, List.of());

    public static ModelBlendPlan resolve(ProgramDirectives directives) {
        var overrides = directives.getBufferBlendOverrides();
        if (overrides.isEmpty()) return LEGACY;
        if (directives.getBlendModeOverride().orElse(null) != BlendModeOverride.OFF)
            return new ModelBlendPlan(true, List.of());

        // Iris directives name colortex indices; GL indexes the active draw slots.
        var slots = new ArrayList<BufferBlendInformation>();
        int[] targets = directives.getDrawBuffers();
        for (int slot = 0; slot < targets.length; slot++) {
            int target = targets[slot];
            BlendMode mode = null;
            for (var override : overrides) {
                if (override.index() == target) mode = override.blendMode();
            }
            slots.add(new BufferBlendInformation(slot, mode));
        }
        return new ModelBlendPlan(true, List.copyOf(slots));
    }

    /** Called inside the draw-state scope after Iris applies the shader. */
    public void applyAttachmentState() {
        for (var slot : drawSlots) {
            int index = slot.index();
            GL30.glColorMaski(index, true, true, true, true);
            BlendMode mode = slot.blendMode();
            if (mode == null) {
                GL30.glDisablei(GL11.GL_BLEND, index);
            } else {
                GL30.glEnablei(GL11.GL_BLEND, index);
                GL40.glBlendEquationSeparatei(index, GL14.GL_FUNC_ADD, GL14.GL_FUNC_ADD);
                GL40.glBlendFuncSeparatei(index, mode.srcRgb(), mode.dstRgb(), mode.srcAlpha(), mode.dstAlpha());
            }
        }
    }

    public String report() {
        return nativeAttachments ? "native per-attachment blend" : "legacy translucent blend fallback";
    }
}
