package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import foundry.veil.api.client.render.VeilRenderSystem;
import foundry.veil.api.client.render.framebuffer.VeilFramebuffers;
import foundry.veil.api.client.render.post.PostPipeline;
import foundry.veil.api.client.registry.PostPipelineStageRegistry;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.opengl.GL11;

/** Resolves bloom from the impact's own radiance after the vanilla volume draw. */
final class GeodeImpactBloom {
    private static final ResourceLocation PIPELINE =
            ResourceLocation.fromNamespaceAndPath(CreateManaIndustry.MODID, "geode_impact_bloom");
    private static boolean reportedFailure;

    private GeodeImpactBloom() {}

    static void draw(int volume) {
        try {
            var renderer = VeilRenderSystem.renderer();
            var manager = renderer.getPostProcessingManager();
            var pipeline = manager.getPipeline(PIPELINE);
            var shader = renderer.getShaderManager().getShader(PIPELINE);
            if (pipeline == null || shader == null || !shader.isValid()
                    || renderer.getFramebufferManager().getFramebuffer(VeilFramebuffers.POST) == null) return;
            manager.runPipeline(new BloomInput(pipeline, volume));
        } catch (RuntimeException | LinkageError failure) {
            if (!reportedFailure) {
                reportedFailure = true;
                CreateManaIndustry.LOGGER.warn("Geode impact bloom pipeline unavailable", failure);
            }
        }
    }

    private record BloomInput(PostPipeline pipeline, int volume) implements PostPipeline {
        @Override
        public void apply(Context context) {
            context.setTexture("CmiVolume", GL11.GL_TEXTURE_2D, volume, 0);
            pipeline.apply(context);
        }

        @Override
        public PostPipelineStageRegistry.PipelineType<? extends PostPipeline> getType() {
            return pipeline.getType();
        }
    }
}
