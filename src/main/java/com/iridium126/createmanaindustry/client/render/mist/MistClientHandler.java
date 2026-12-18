package com.iridium126.createmanaindustry.client.render.mist;

import com.iridium126.createmanaindustry.content.fluids.mist.MistSpace;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.iridium126.createmanaindustry.CMIFluids;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import com.iridium126.createmanaindustry.content.fluids.mist.MistSync;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.math.Axis;

import com.iridium126.createmanaindustry.client.render.shaderpack.WorldEffectProgram;
import com.iridium126.createmanaindustry.client.render.shaderpack.ScreenEffectBounds;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import net.minecraft.world.level.LightLayer;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
import net.neoforged.neoforge.fluids.FluidStack;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import com.iridium126.createmanaindustry.client.render.shaderpack.IrisShadowTextures;

/**
 * Client-side handler that collects active Kinetic Atomizer positions and
 * provides the animated source data to the world-effect renderer.
 * <p>
 * Active atomizers are tracked via a {@link ConcurrentHashMap} populated by
 * {@link #setActive(BlockPos, FluidStack)} which should be called from the
 * atomizer block entity's client-side sync handler.
 * <p>
 * Call {@link #init()} once during client setup.
 */
public final class MistClientHandler {

    private static final int MAX_ATOMIZERS = 32;
    private static final net.minecraft.core.Direction[] LIGHT_DIRECTIONS = net.minecraft.core.Direction.values();
    /** Radius units per render frame during appear/disappear/change transitions. */
    private static final float RADIUS_LERP_SPEED = 0.5f;
    /** Below this radius a source is considered vanished and not mergeable. */
    private static final float MIN_MERGE_RADIUS = 0.01f;
    /** Absorption multiplier when the camera is outside every mist volume. */
    private static final float OUTSIDE_ABSORPTION = 0.25f;
    /** Mist concentration at which absorption reaches its full value. */
    private static final float FULL_ABSORPTION_CONC = 0.5f;

    /** Per-source client data with animation state for smooth radius transitions. */
    private static final class MistSourceData {
        java.util.UUID owner;
        int missingFrames;
        FluidStack fluid;          // mutable: follows a recipe/machine fluid switch in place
        float displayRadius;   // current rendered radius, lerps toward target each frame
        float targetRadius;    // desired radius from server
        boolean fading;        // true = target is 0, remove when display reaches 0

        MistSourceData(FluidStack fluid, int radius) {
            this.fluid = fluid;
            this.targetRadius = radius;
            this.displayRadius = 0f; // start at 0 for fade-in animation
            this.fading = false;
        }

        /*boolean isAnimating() {
            return Math.abs(displayRadius - targetRadius) > 0.01f;
        }*/
    }

    /** Client-side registry of active atomizer positions and their per-source data. */
    private static final Map<BlockPos, MistSourceData> activeSources = new ConcurrentHashMap<>();

    // Per-source layout: x, y, z, invRadiusSq, colorIndex, absorptionScale (6 floats).
    // invRadiusSq (0 for vanished sources) lets the shader test d2 * invR2 <= 1
    // with a multiply instead of a division in the hot loop.
    private static final float[] atomizerData = new float[MAX_ATOMIZERS * 6];
    // One RGBA entry per distinct fluid present among the packed sources:
    // r, g, b plus the glow emission (light level derived, mistGlowStrength scaled).
    private static final float[] paletteData = new float[MAX_ATOMIZERS * 4];
    private static final float[] sourceLight = new float[MAX_ATOMIZERS * 2];
    private static final Vector4f projectedCorner = new Vector4f();
    private static int[] tileMasks = new int[0];
    private static long lightTick = Long.MIN_VALUE;
    private static int atomizerCount = 0;
    private static int paletteCount = 0;
    private static boolean initialized = false;
    private static boolean dirty = true;

    /** Cache of extracted fluid texture colors, keyed by still texture ResourceLocation. */
    private static final Map<ResourceLocation, float[]> fluidColorCache = new HashMap<>();

    private MistClientHandler() {}

    public static void refreshPalette() {
        fluidColorCache.clear();
        dirty = true;
    }

    /**
     * Registers synchronization and the world-effect pass.
     */
    public static void init() {
        if (initialized)
            return;
        initialized = true;

        // Bridge: register for client sync notifications from atomizer BEs
        // and other mist sources (e.g. timed recipe byproducts).
        MistSync.registerSyncCallback(data ->
                MistClientHandler.setActive(data.pos(), data.fluid(), data.radius(), data.owner()));

        MistIrisHook.init();
    }

    /**
     * Called by the atomizer BE when its active state is synced to the client.
     * An empty FluidStack starts a fade-out; the source is removed when the
     * displayed radius reaches zero.
     */
    public static void setActive(BlockPos pos, FluidStack fluid, int radius) {
        setActive(pos, fluid, radius, MistSpace.owner(Minecraft.getInstance().level, pos));
    }

    public static void setActive(BlockPos pos, FluidStack fluid, int radius, java.util.UUID owner) {
        var minecraft = Minecraft.getInstance();
        if (!minecraft.isSameThread()) {
            var level = minecraft.level;
            var copy = fluid.copy();
            var source = pos.immutable();
            minecraft.execute(() -> {
                if (minecraft.level == level) setActive(source, copy, radius, owner);
            });
            return;
        }
        if (fluid.isEmpty()) {
            // Start fade-out instead of immediate removal
            MistSourceData existing = activeSources.get(pos);
            if (existing != null && java.util.Objects.equals(existing.owner, owner)) {
                existing.targetRadius = 0f;
                existing.fading = true;
            }
        } else {
            MistSourceData existing = activeSources.get(pos);
            if (existing != null) {
                // Same or different fluid — mutate in place. Updating `fluid`
                // keeps the palette in sync with a recipe/machine switch (e.g. a
                // basin now vaporizing a different mist) while the radius
                // animation stays continuous; dirty=true triggers a repack that
                // re-indexes this source against the new fluid's palette entry.
                existing.fluid = fluid;
                existing.targetRadius = radius;
                existing.fading = false;
            } else {
                // New source — display starts at 0, lerps to target (fade-in)
                activeSources.put(pos.immutable(), new MistSourceData(fluid, radius));
            }
            activeSources.get(pos).owner = owner;
        }
        dirty = true;

    }

    /**
     * Clears all client mist sources. Called when the client's level/dimension
     * changes so sources from a previous dimension don't linger at the same
     * absolute coordinates (the map is keyed by BlockPos only).
     */
    public static void clearAll() {
        activeSources.clear();
        dirty = true;
        lightTick = Long.MIN_VALUE;
        atomizerCount = 0;
        paletteCount = 0;
    }

    // --- animation ------------------------------------------------------------

    /**
     * Advances all radius animations by one frame. Removes fully-faded sources
     * and cleans up the pipeline when no sources remain.
     * <p>
     * Called by the main-view world-effect pass.
     *
     * @return true while any source is still animating (triggers a repack)
     */
    private static boolean updateAnimations() {
        boolean anyAnimating = false;
        var it = activeSources.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            MistSourceData data = entry.getValue();

            if (data.owner != null) anyAnimating = true;
            // Lerp display toward target
            float diff = data.targetRadius - data.displayRadius;
            if (Math.abs(diff) <= 0.01f) {
                data.displayRadius = data.targetRadius;
            } else {
                float step = Math.signum(diff) * Math.min(RADIUS_LERP_SPEED, Math.abs(diff));
                data.displayRadius += step;
                anyAnimating = true;
            }

            // Remove fully-faded sources (fade-out completed)
            if (data.fading && data.displayRadius <= 0.01f) {
                it.remove();
                anyAnimating = true;
            }
        }

        return anyAnimating;
    }

    /** Updates animations and camera-dependent absorption once per main-view frame. */
    static void tickMist() {
        boolean animating = updateAnimations();
        if (dirty || animating) {
            lightTick = Long.MIN_VALUE;
            packAtomizerData();
            dirty = false;
        }
        // Camera-dependent per-source absorption — refresh every frame
        updateAbsorptionScales();
        updateSourceLight();
    }

    /** True while any mist source is present (fade-outs included). */
    static boolean isMistActive() {
        return !activeSources.isEmpty();
    }

    static void applyMistUniforms(WorldEffectProgram shader) {
        shader.getUniform("CmiMistLight").setFloats(sourceLight);
        shader.getUniform("CmiMistLocalLight").setInt(1);
        var level = Minecraft.getInstance().level;
        shader.getUniform("CmiMistTime").setFloat(level == null ? 0 : (level.getGameTime() % 24000
                + Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(true)) / 24000.0f);
        shader.getUniform("CmiMistDaylight").setFloat(level != null && level.dimensionType().hasSkyLight()
                ? 1.0f - level.getRainLevel(1) * 0.55f : 0.0f);
        var countUniform = shader.getUniform("AtomizerCount");
        if (countUniform != null)
            countUniform.setInt(atomizerCount);

        var dataUniform = shader.getUniform("AtomizerData");
        if (dataUniform != null)
            dataUniform.setFloats(atomizerData);

        var paletteUniform = shader.getUniform("MistPalette");
        if (paletteUniform != null)
            paletteUniform.setColors(paletteData);

        var paletteCountUniform = shader.getUniform("PaletteCount");
        if (paletteCountUniform != null)
            paletteCountUniform.setInt(paletteCount);

        var opacityUniform = shader.getUniform("MistOpacity");
        if (opacityUniform != null)
            opacityUniform.setFloat(0.4f);

        var densityUniform = shader.getUniform("MistDensity");
        if (densityUniform != null)
            densityUniform.setFloat(0.25f);

        var stepUniform = shader.getUniform("MistStepScale");
        if (stepUniform != null)
            stepUniform.setFloat(0.8f);

        var sunUniform = shader.getUniform("SunDirection");
        if (sunUniform != null) {
            if (Minecraft.getInstance().level != null) {
                Vector3f sunDir = getSunDirectionWorld();
                sunUniform.setVector(sunDir.x, sunDir.y, sunDir.z);
            } else {
                sunUniform.setVector(-0.7f, 0.5f, 0.3f);
            }
        }

        // Tyndall debug visualization: color the mist by the shadow sample. The branch only
        // exists in the iris mist program, and the config reloads live.
        var debugShadowUniform = shader.getUniform("DebugShadowVisualization");
        if (debugShadowUniform != null)
            debugShadowUniform.setInt(ClientConfig.mistDebugShadow ? 1 : 0);
    }

    /**
     * World-space unit vector toward the sun, mirroring the vanilla
     * {@code renderSky} / iris {@code CelestialUniforms} celestial rotation so the
     * mist beams point at the same sun as Photon's volumetric fog:
     * {@code sunDir = YP(-90°) · ZP(sunPathRotation) · XP(getTimeOfDay·360°) · (0,1,0)}.
     * {@code getTimeOfDay()} is the smoothed day cycle where 0 = noon (sun overhead);
     * {@code sunPathRotation} comes from the active shaderpack (Photon ships -35),
     * falling back to -35 when iris is absent.
     */
    static Vector3f getSunDirectionWorld() {
        Minecraft mc = Minecraft.getInstance();
        float skyAngle = mc.level.getTimeOfDay(mc.getTimer().getGameTimeDeltaTicks());
        Matrix4f celestial = new Matrix4f();
        celestial.rotate(Axis.YP.rotationDegrees(-90.0F));
        celestial.rotate(Axis.ZP.rotationDegrees(IrisShadowTextures.getSunPathRotation()));
        celestial.rotate(Axis.XP.rotationDegrees(skyAngle * 360.0F));
        return celestial.transformDirection(0.0F, 1.0F, 0.0F, new Vector3f()).normalize();
    }

    private static void updateSourceLight() {
        var level = Minecraft.getInstance().level;
        if(level == null || lightTick == level.getGameTime() / 4) return;
        lightTick = level.getGameTime() / 4;
        var sample=new BlockPos.MutableBlockPos();
        for(int i=0;i<atomizerCount;i++){
            int offset = i * 6;
            int x=net.minecraft.util.Mth.floor(atomizerData[offset]);
            int y=net.minecraft.util.Mth.floor(atomizerData[offset+1]);
            int z=net.minecraft.util.Mth.floor(atomizerData[offset+2]);
            // Sample the air immediately around the nozzle, avoiding the solid emitter block.
            int sky = 0, block = 0;
            for(var direction : LIGHT_DIRECTIONS){
                sample.set(x+direction.getStepX(),y+direction.getStepY(),z+direction.getStepZ());
                sky += level.getBrightness(LightLayer.SKY,sample);
                block += level.getBrightness(LightLayer.BLOCK,sample);
            }
            sourceLight[2*i] = sky / 90.0f;
            sourceLight[2*i+1] = block / 90.0f;
        }
    }

    public record Coverage(ScreenEffectBounds.Rect bounds, int[] masks, int columns, int rows, boolean half) {}

    /** CPU binning touches at most 32 conservative projected boxes. One bit represents one source. */
    public static Coverage coverage(Matrix4fc clip, Vec3 camera, int width, int height) {
        int columns = (width + 15) / 16, rows = (height + 15) / 16;
        if(tileMasks.length != columns*rows)tileMasks=new int[columns*rows];
        else Arrays.fill(tileMasks,0);
        ScreenEffectBounds.Rect bounds=null;
        boolean crowded=false;
        for(int i=0;i<atomizerCount;i++){
            int o=i*6;
            double inv=atomizerData[o+3];
            if(inv <= 0)continue;
            double radius=1/Math.sqrt(inv);
            double x=atomizerData[o]-camera.x,y=atomizerData[o+1]-camera.y,z=atomizerData[o+2]-camera.z;
            double extent=64+radius;
            if(x*x+y*y+z*z>extent*extent)continue;
            var rect=ScreenEffectBounds.project(clip,projectedCorner,width,height,
                    x-radius,y-radius,z-radius,x+radius,y+radius,z+radius);
            if(rect==null)continue;
            rect=rect.pad(4,width,height);
            bounds=bounds==null?rect:bounds.union(rect);
            for(int row=rect.y0()/16;row<=(rect.y1()-1)/16;row++){
                for(int col=rect.x0()/16;col<=(rect.x1()-1)/16;col++){
                    int index=row*columns+col;
                    tileMasks[index]|=1<<i;
                    crowded|=Integer.bitCount(tileMasks[index])>=8;
                }
            }
        }
        if(bounds==null)return null;
        int covered=0;
        for(int mask:tileMasks)if(mask!=0)covered++;
        return new Coverage(bounds,tileMasks,columns,rows,crowded || 4L*covered>=tileMasks.length);
    }

    private static void packAtomizerData() {
        // Collect sources in a deterministic order (largest radius first).
        List<SourceEntry> sources = new ArrayList<>();
        for (var entry : activeSources.entrySet()) {
            MistSourceData data = entry.getValue();
            BlockPos pos = entry.getKey();
            var center = MistSpace.render(Minecraft.getInstance().level, pos, data.owner);
            if (center == null) {
                if (++data.missingFrames > 120) activeSources.remove(pos,data);
                continue;
            }
            data.missingFrames = 0;
            sources.add(new SourceEntry((float) center.x, (float) center.y, (float) center.z,
                    data.displayRadius, data.fluid, data.fading, data.targetRadius));
        }
        sources.sort((a, b) -> Float.compare(b.radius, a.radius));

        // Merge adjacent same-fluid sources only when over the slot budget.
        List<PackedSource> packed = new ArrayList<>();
        if (sources.size() > MAX_ATOMIZERS) {
            packed = mergeSources(sources);
            // Deterministic fallback: if merging cannot fit everything, keep the
            // largest-radius sources instead of dropping arbitrary ones.
            if (packed.size() > MAX_ATOMIZERS) {
                packed.sort((a, b) -> Float.compare(b.radius, a.radius));
                packed = packed.subList(0, MAX_ATOMIZERS);
            }
        } else {
            for (SourceEntry s : sources)
                packed.add(s.asPacked());
        }

        // Build the color palette (one entry per distinct fluid) and pack.
        Map<Fluid, Integer> paletteIndex = new HashMap<>();
        paletteCount = 0;
        int count = 0;
        for (PackedSource s : packed) {
            int idx = paletteIndex.computeIfAbsent(s.fluid.getFluid(), fluid -> {
                float[] color = getCachedFluidColor(s.fluid);
                int i = paletteCount;
                paletteData[i * 4] = color[0];
                paletteData[i * 4 + 1] = color[1];
                paletteData[i * 4 + 2] = color[2];
                // Glow emission mirrors the fluid's own light level (mana/soul 15,
                // media 10, water 0), scaled by the global config multiplier.
                int lightLevel = fluid.getFluidType().getLightLevel(new FluidStack(fluid, 1));
                paletteData[i * 4 + 3] = (float) Math.min(1.0, lightLevel / 15.0)
                        * (float) ClientConfig.mistGlowStrength;
                paletteCount++;
                return i;
            });
            int base = count * 6;
            atomizerData[base] = s.x;
            atomizerData[base + 1] = s.y;
            atomizerData[base + 2] = s.z;
            atomizerData[base + 3] = s.radius <= MIN_MERGE_RADIUS ? 0f : 1f / (s.radius * s.radius);
            atomizerData[base + 4] = idx;
            atomizerData[base + 5] = 1.0f; // overwritten every frame by updateAbsorptionScales
            count++;
        }
        atomizerCount = count;
    }

    /**
     * Updates each packed source's own absorption scale from the camera's
     * position relative to that source, continuously in the source's
     * concentration at the camera (same packed data the shader renders):
     * {@link #OUTSIDE_ABSORPTION} at the rim, ramping up linearly to full
     * absorption at {@link #FULL_ABSORPTION_CONC}. Called every frame — the
     * camera moves even when the sources do not.
     */
    private static void updateAbsorptionScales() {
        Vec3 cam = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        for (int i = 0; i < atomizerCount; i++) {
            int base = i * 6;
            float dx = atomizerData[base] - (float) cam.x;
            float dy = atomizerData[base + 1] - (float) cam.y;
            float dz = atomizerData[base + 2] - (float) cam.z;
            float invR2 = atomizerData[base + 3];
            float conc = 0.0f;
            if (invR2 > 0.0f) {
                float r = (float) (1.0 / Math.sqrt(invR2));
                float d = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (d <= r)
                    conc = 1.0f - d / r;
            }
            float t = Math.min(1.0f, conc / FULL_ABSORPTION_CONC);
            atomizerData[base + 5] = OUTSIDE_ABSORPTION + (1.0f - OUTSIDE_ABSORPTION) * t;
        }
    }

    /**
     * Merges adjacent same-fluid sources when the active count exceeds the slot
     * budget, so no source silently vanishes. Render-only (the server-side
     * field is untouched) and stateless per frame.
     * <p>
     * Fading sources are never merged — they must keep their shrinking radius
     * so fade-outs stay smooth. A pair (a, b) of the same fluid merges when the
     * centers are close ({@code d <= 0.5 * min(r)} — small visual error: halo
     * up to ~19% extra area, peak dip up to 20%) or when one disk fully
     * contains the other (support-exact). The merged source sits at the
     * midpoint with radius {@code max(rA, rB) + d / 2}, which covers both
     * original supports. The pair with the smallest {@code d / min(r)} error is
     * merged first; merging stops when the budget is met or no valid pair
     * remains.
     */
    private static List<PackedSource> mergeSources(List<SourceEntry> sources) {
        List<PackedSource> result = new ArrayList<>();
        List<PackedSource> pool = new ArrayList<>();
        for (SourceEntry s : sources) {
            if (s.fading || s.targetRadius <= MIN_MERGE_RADIUS)
                result.add(s.asPacked());
            else
                pool.add(s.asPacked());
        }

        while (result.size() + pool.size() > MAX_ATOMIZERS) {
            int bestA = -1;
            int bestB = -1;
            float bestScore = Float.MAX_VALUE;
            for (int i = 0; i < pool.size(); i++) {
                for (int j = i + 1; j < pool.size(); j++) {
                    PackedSource a = pool.get(i);
                    PackedSource b = pool.get(j);
                    if (a.fluid.getFluid() != b.fluid.getFluid())
                        continue;
                    float d = (float) Math.sqrt(sq(a.x - b.x) + sq(a.y - b.y) + sq(a.z - b.z));
                    float minR = Math.min(a.radius, b.radius);
                    if (d <= 0.5f * minR || d + minR <= Math.max(a.radius, b.radius)) {
                        float score = d / minR;
                        if (score < bestScore) {
                            bestScore = score;
                            bestA = i;
                            bestB = j;
                        }
                    }
                }
            }
            if (bestA < 0)
                break; // no mergeable pair remains — the budget cannot be met

            PackedSource a = pool.remove(bestB); // remove the higher index first
            PackedSource b = pool.remove(bestA);
            float d = (float) Math.sqrt(sq(a.x - b.x) + sq(a.y - b.y) + sq(a.z - b.z));
            float cx = (a.x + b.x) * 0.5f;
            float cy = (a.y + b.y) * 0.5f;
            float cz = (a.z + b.z) * 0.5f;
            float radius = Math.max(a.radius, b.radius) + d * 0.5f;
            pool.add(new PackedSource(cx, cy, cz, radius, a.fluid));
        }

        result.addAll(pool);
        return result;
    }

    private static float sq(float v) {
        return v * v;
    }

    /** A live source snapshot for packing. */
    private static final class SourceEntry {
        final float x, y, z;
        final float radius;
        final FluidStack fluid;
        final boolean fading;
        final float targetRadius;

        SourceEntry(float x, float y, float z, float radius, FluidStack fluid, boolean fading, float targetRadius) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.radius = radius;
            this.fluid = fluid;
            this.fading = fading;
            this.targetRadius = targetRadius;
        }

        PackedSource asPacked() {
            return new PackedSource(x, y, z, radius, fluid);
        }
    }

    /** A source ready for the uniform arrays: a single source or a merged cluster. */
    private static final class PackedSource {
        final float x, y, z;
        final float radius;
        final FluidStack fluid;

        PackedSource(float x, float y, float z, float radius, FluidStack fluid) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.radius = radius;
            this.fluid = fluid;
        }
    }

    // --- Fluid color extraction ---

    /**
     * Returns the cached RGB color (float[3], values 0..1) for a fluid. Manual
     * mappings for common fluids; falls back to extracting dominant color from the
     * fluid's still texture.
     * <p>
     * Must be called on the render thread.
     */
    private static float[] getCachedFluidColor(FluidStack stack) {
        Fluid fluid = stack.getFluid();

        // --- Manual mappings ---
        if (fluid == Fluids.WATER || fluid == Fluids.FLOWING_WATER)
            return new float[]{1.0f, 1.0f, 1.0f};

        if (fluid == CMIFluids.LIQUID_MANA.get() || fluid == CMIFluids.LIQUID_MANA.getSource())
            return new float[]{0.231f, 0.831f, 0.957f}; // liquid mana still-texture dominant

        if (fluid == CMIFluids.LIQUID_MEDIA.get() || fluid == CMIFluids.LIQUID_MEDIA.getSource())
            return new float[]{0.729f, 0.561f, 0.918f}; // liquid media still-texture dominant

        if (fluid == CMIFluids.LIQUID_SOUL.get() || fluid == CMIFluids.LIQUID_SOUL.getSource())
            return new float[]{0.35f, 0.55f, 1.0f}; // soul blue

        if (fluid == CMIFluids.MOLTEN_ROSE_QUARTZ.get() || fluid == CMIFluids.MOLTEN_ROSE_QUARTZ.getSource())
            return new float[]{0.855f, 0.38f, 0.478f}; // molten rose quartz still-texture dominant

        // --- Texture-based extraction ---
        ResourceLocation texLoc = IClientFluidTypeExtensions.of(fluid).getStillTexture(stack);
        if (texLoc == null)
            return new float[]{1.0f, 1.0f, 1.0f};

        return fluidColorCache.computeIfAbsent(texLoc, MistClientHandler::extractColorFromTexture);
    }

    /**
     * Extracts the dominant color from a block atlas sprite texture using sparse
     * sampling. Skips mostly transparent pixels. Falls back to white on failure.
     * <p>
     * Performance: step=4 on a 16x16 texture = ~16 pixel reads. Result is cached
     * per texture location for the lifetime of the session.
     */
    private static float[] extractColorFromTexture(ResourceLocation texLoc) {
        TextureAtlasSprite sprite = Minecraft.getInstance()
                .getTextureAtlas(InventoryMenu.BLOCK_ATLAS)
                .apply(texLoc);
        NativeImage image = sprite.contents().getOriginalImage();

        if (image == null)
            return new float[]{1.0f, 1.0f, 1.0f};

        int w = image.getWidth();
        int h = image.getHeight();
        int sampleStep = Math.max(1, Math.min(w, h) / 4); // sample every ~4th pixel

        double rSum = 0, gSum = 0, bSum = 0;
        int count = 0;

        for (int y = 0; y < h; y += sampleStep) {
            for (int x = 0; x < w; x += sampleStep) {
                int rgba = image.getPixelRGBA(x, y);
                int a = (rgba >> 24) & 0xFF;
                if (a < 128)
                    continue; // skip mostly transparent pixels
                rSum += (rgba >> 16) & 0xFF;
                gSum += (rgba >> 8) & 0xFF;
                bSum += rgba & 0xFF;
                count++;
            }
        }

        if (count == 0)
            return new float[]{1.0f, 1.0f, 1.0f};

        return new float[]{
            (float) (rSum / count / 255.0),
            (float) (gSum / count / 255.0),
            (float) (bSum / count / 255.0)
        };
    }
}
