package com.iridium126.createmanaindustry.mixin.iris;

import com.iridium126.createmanaindustry.client.allaystorm.rift.RiftRenderFrame;
import com.iridium126.createmanaindustry.client.dlss.DlssRuntime;
import com.iridium126.createmanaindustry.client.dlss.IterationRpNrd;
import com.iridium126.createmanaindustry.client.dlss.IterationRpPipelineAccess;
import com.iridium126.createmanaindustry.client.dlss.IterationRpTrace;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackSession;
import com.iridium126.createmanaindustry.client.xessfg.XessFgIrisOptions;
import com.iridium126.createmanaindustry.client.xessfg.XessFgCoordinates;
import com.iridium126.createmanaindustry.client.xessfg.XessFgRuntime;
import net.irisshaders.iris.gui.option.IrisVideoSettings;
import net.irisshaders.iris.pathways.colorspace.ColorSpace;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import net.irisshaders.iris.uniforms.SystemTimeUniforms;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = IrisRenderingPipeline.class, remap = false)
abstract class XessFgIrisMixin implements IterationRpPipelineAccess {
    @Unique private IterationRpNrd cmi$nrd;
    @Unique private long cmi$nrdFailure = -1;
    @Unique private IterationRpTrace cmi$trace;
    @Unique private long cmi$traceFailure = -1;

    @Override
    public IterationRpNrd cmi$nrd() { return cmi$nrd; }
    @Override
    public IterationRpTrace cmi$trace() { return cmi$trace; }

    @Inject(method = "beginLevelRendering", at = @At("HEAD"))
    private void cmi$beginXessFgIris(CallbackInfo ci) {
        if (RiftRenderFrame.auxiliary()) return;
        var pack = ShaderPackSession.current();
        if (pack.iterationRpRtxContract()) pack.beginIterationRpRtxFrame();
        cmi$beginTrace(pack);
        boolean nrd = pack.nrdSources() && pack.rtxOwnsRaster() && ClientConfig.iterationRpRtx().nrd();
        if (!nrd && cmi$nrd != null) cmi$closeNrd();
        if (XessFgRuntime.requested() || DlssRuntime.irisActive() || nrd) {
            var client = Minecraft.getInstance();
            var camera = client.gameRenderer.getMainCamera();
            var target = client.getMainRenderTarget();
            var coordinates = cmi$coordinates(pack, client, camera, target.width, target.height);
            if (nrd) cmi$beginNrd(pack, coordinates, target.width, target.height);
            XessFgRuntime.irisBegin(pack.generation(), DlssRuntime.irisCoordinates(coordinates),
                    camera, target.width, target.height, pack.terrainMotion());
        }
    }

    @Inject(method = "finalizeLevelRendering", at = @At("HEAD"))
    private void cmi$captureXessFgIris(CallbackInfo ci) {
        if ((!XessFgRuntime.requested() && !DlssRuntime.irisActive() && cmi$nrd == null)
                || RiftRenderFrame.auxiliary() || IrisVideoSettings.colorSpace != ColorSpace.SRGB) return;
        var pack = ShaderPackSession.current();
        var client = Minecraft.getInstance();
        if (client.level == null) return;
        var target = client.getMainRenderTarget();
        var state = CapturedRenderingState.INSTANCE;
        var camera = client.gameRenderer.getMainCamera();
        var coordinates = DlssRuntime.irisCoordinates(cmi$coordinates(pack, client, camera, target.width, target.height));
        if (coordinates == null) return;
        var targets = ((NativeSkyPipelineAccess) this).cmi$targets();
        int depth = client.options.getCameraType().isFirstPerson()
                ? targets.getDepthTextureNoHand().getTextureId() : targets.getDepthTexture();
        int handDepth = depth == targets.getDepthTexture() ? 0 : targets.getDepthTexture();
        DlssRuntime.irisDepth(depth, handDepth, camera, state.getGbufferModelView(), state.getGbufferProjection(), coordinates);
        if (cmi$nrd != null)
            cmi$nrd.pose(camera, state.getGbufferModelView(), DlssRuntime.stableProjection(state.getGbufferProjection()), coordinates);
        XessFgRuntime.irisDepth(depth, handDepth, target.width, target.height, camera,
                state.getGbufferModelView(), DlssRuntime.stableProjection(state.getGbufferProjection()), coordinates);
    }

    @Inject(method = "finalizeLevelRendering", at = @At("RETURN"))
    private void cmi$endNrd(CallbackInfo ci) {
        if (cmi$nrd != null && !RiftRenderFrame.auxiliary()) cmi$nrd.end();
    }

    @Inject(method = "destroy", at = @At("HEAD"))
    private void cmi$destroyNrd(CallbackInfo ci) {
        cmi$closeNrd();
        cmi$closeTrace();
    }

    @Unique
    private void cmi$closeTrace() {
        if (cmi$trace != null) cmi$trace.close();
        cmi$trace = null;
        cmi$traceFailure = -1;
    }

    @Unique
    private void cmi$beginTrace(ShaderPackSession pack) {
        if (!pack.dxrSources() || !pack.rtxOwnsRaster() || !ClientConfig.iterationRpRtx().dxr()) {
            if (cmi$trace != null) cmi$closeTrace();
            return;
        }
        var client = Minecraft.getInstance();
        var target = client.getMainRenderTarget();
        int width = target.width, height = target.height;
        if (client.level == null) return;
        if (cmi$trace != null && !cmi$trace.matches(pack, client.level, width, height)) cmi$closeTrace();
        long request = (long) width << 32 | Integer.toUnsignedLong(height);
        if (cmi$trace == null && cmi$traceFailure != request) {
            try {
                cmi$trace = new IterationRpTrace(client, (NativeSkyPipelineAccess) this, pack, width, height);
                pack.rayStatus("");
            } catch (java.io.IOException | RuntimeException | LinkageError failure) {
                cmi$traceFailure = request;
                pack.rayStatus("native voxel tracing: " + failure.getMessage());
            }
        }
        if (cmi$trace != null) cmi$trace.begin();
    }

    @Unique
    private void cmi$closeNrd() {
        if (cmi$nrd != null) cmi$nrd.close();
        cmi$nrd = null;
        cmi$nrdFailure = -1;
    }

    @Unique
    private void cmi$beginNrd(ShaderPackSession pack, XessFgCoordinates coordinates, int width, int height) {
        if (coordinates == null || coordinates.scaleX() != 1 || coordinates.scaleY() != 1
                || coordinates.warp() != XessFgCoordinates.Warp.NONE) {
            cmi$closeNrd();
            pack.nrdStatus("native selected: external reconstruction, viewport or warp owns the raster");
            return;
        }
        if (cmi$nrd != null && !cmi$nrd.matches(pack, width, height)) cmi$closeNrd();
        if (cmi$nrd == null) {
            long request = (long) width << 32 | Integer.toUnsignedLong(height);
            if (request == cmi$nrdFailure) return;
            try {
                var pipeline = (DlssIrisAccess.Pipeline) this;
                cmi$nrd = new IterationRpNrd((NativeSkyPipelineAccess) this,
                        (DlssIrisAccess.Composites) pipeline.cmi$composites(), pack, width, height);
                cmi$nrdFailure = -1;
            } catch (java.io.IOException | RuntimeException | LinkageError failure) {
                cmi$nrdFailure = request;
                pack.nrdStatus("native selected: " + failure.getMessage());
                pack.sigmaStatus("native shadow: NRD initialization failed");
                return;
            }
        }
        cmi$nrd.begin(coordinates);
        pack.nrdAvailable(cmi$nrd.hasRadiance());
    }

    @Unique
    private static XessFgCoordinates cmi$coordinates(ShaderPackSession pack, Minecraft client, Camera camera, int width, int height) {
        if (pack.xessFgPack() == null || pack.options() == null || client.level == null
                || IrisVideoSettings.colorSpace != ColorSpace.SRGB) return null;
        int fluid = switch (camera.getFluidInCamera()) {
            case WATER -> 1;
            case LAVA -> 2;
            case POWDER_SNOW -> 3;
            default -> 0;
        };
        return pack.xessFgPack().coordinates(new XessFgIrisOptions(pack.options()), SystemTimeUniforms.COUNTER.getAsInt(),
                width, height, fluid, client.level.getRainLevel(CapturedRenderingState.INSTANCE.getTickDelta()) > .02f,
                SystemTimeUniforms.TIMER.getFrameTimeCounter());
    }
}
