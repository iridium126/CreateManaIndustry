package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.client.particles.engine.ParticleSpace;

import com.iridium126.createmanaindustry.content.allaystorm.network.StormWaveUpdate;
import java.util.BitSet;
import com.iridium126.createmanaindustry.client.particles.emitter.EmitCommandWriter;

import com.iridium126.createmanaindustry.client.particles.engine.ParticleBuffers;
import com.iridium126.createmanaindustry.content.allaystorm.AllayStormData;
import com.iridium126.createmanaindustry.content.allaystorm.AllayStormManager;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormStatePacket;

import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import com.iridium126.createmanaindustry.infrastructure.output.CMILog;

/**
 * Render-thread Storm state, scheduling and server feedback policy.
 * Shared-pool resources and dispatch bindings belong to the engine-owned port.
 * Per-member work uses this domain's state and performs no engine discovery.
 */
public final class AllayStormRuntime {
    public static final AllayStormRuntime INSTANCE=new AllayStormRuntime(
            com.iridium126.createmanaindustry.client.particles.engine.StormParticlePorts.engine());

    private final StormParticlePort particles;
    private com.iridium126.createmanaindustry.client.particles.engine.spatial.StormNativeInputs nativeInputs;

    public AllayStormRuntime(StormParticlePort particles) {
        this.particles = java.util.Objects.requireNonNull(particles);
    }

    // ---- shared simulation clock --------------------------------------------
    /**
     * Shared simulation clock: {@code (gameTime mod 2^21) / 20} seconds. All
     * clients derive the SAME value (integer modulo, no accumulation), so the
     * vortex phases and correction-slot timestamps agree
     * without any clock sync. Float precision at the 2^21-tick wrap horizon
     * (~29 h of continuous uptime) stays at ~8 ms; the wrap itself perturbs
     * the orbit once per period — accepted (boss fights never span it).
     * Consumed beyond the storm proper by the allay pose paths (model render
     * uniform, shader-pack merge hook) — hence "shared".
     */
    private float timeSec = 0f;
    private float renderPartial;

    /** Advances the shared clock from the level's game time (render thread). */
    public void tickClock(long gameTime) {tickClock(gameTime,0);}
    public void tickClock(long gameTime,float partialTick) {
        this.gameTimeNow = gameTime;
        if (stormActive) StormFeedback.INSTANCE.advanceCorrections(gameTime);
        this.renderPartial = partialTick;
        starfallGpu.clock(((gameTime&((1L<<21)-1))+Math.clamp(partialTick,0,1))/20.0);
        this.timeSec = com.iridium126.createmanaindustry.content.allaystorm.StarfallColumnRules.renderSeconds(gameTime,partialTick);
        refreshVisualFrame();
    }

    /** One canonical sample for both motion and growth, shared with the rift and native clouds. */
    private void refreshVisualFrame() {
        var timeline=com.iridium126.createmanaindustry.client.allaystorm.visual.StormCenterView.timeline();
        var frame=timeline.contains(stormIdentity)?timeline.sample(gameTimeNow,renderPartial):null;
        this.center=frame==null?stormAnchor:new Vec3(frame.x(),frame.y(),frame.z());
        double generated=frame==null?stormCount:frame.count();
        this.countInterp=(float)generated;
        if (this.stormActive) {
            this.stormRadius = AllayStormData.vortexRadius(generated);
            var phases = com.iridium126.createmanaindustry.content.allaystorm.AllayStormPhases.evaluate(
                    stormCreationRadius, stormFinalRadius, stormGrowthPerSecond, stormCreatedAtGameTime,
                    gameTimeNow, renderPartial, generated, stormSeed);
            stormRotPhase = phases.rotation();
            stormConvPhase = phases.conveyor();
            stormConvRate = phases.conveyorRate();
            stormOmegaNow = phases.omega();
        }
    }

    /**
     * Applies one {@code ClientboundStormCenterPacket}: the previous current
     * snapshot rolls into prev, the packet becomes current. The FIRST packet
     * initializes both snapshots (no lerp from the stale block anchor).
     * Timestamps share the simulation clock's seconds domain, exactly like
     * the correction slots. {@code velX}/{@code velZ} ride the wire for
     * diagnostics / a future extrapolation path — the clamped lerp ignores
     * them (a late packet freezes the center for under a second, invisible
     * at 2 b/s).
     * <p>
     * The packet's growth state drives two consumers: the generated count
     * joins the double-snapshot interpolation (geometry derivation, see
     * {@link #refreshInterpolatedCount}) and its integer delta joins the
     * spawn backlog (new indices later spawn on the ring and fly in).
     */
    private final com.iridium126.createmanaindustry.content.allaystorm.StormStreamClock centerClock = new com.iridium126.createmanaindustry.content.allaystorm.StormStreamClock();

    public void applyStormCenter(com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormCenterPacket packet) {
        var level = Minecraft.getInstance().level;
        if(level!=null&&level.dimension().location().equals(packet.dimension())
                &&(packet.identity().equals(stormIdentity)||packet.identity().equals(com.iridium126.createmanaindustry.client.allaystorm.visual.StormCenterView.timeline().identity())))
            com.iridium126.createmanaindustry.client.allaystorm.visual.StormCenterView.timeline().offer(packet.identity(),packet.sample());
        if (level == null || !centerClock.accept(packet.identity(), identity(), level.dimension().location(), packet.gameTime())) return;
        applyStormCenter(packet.x(), packet.y(), packet.z(), packet.velX(), packet.velZ(), packet.count(), packet.gameTime());
    }

    private void applyStormCenter(double x, double y, double z, float velX, float velZ,
            int count, long gameTime) {
        if (!this.stormActive)
            return;
        // growth delta: the server's generated population advanced — the new
        // indices join the spawn backlog (members cannot be removed by this
        // stream; only ACTIVATE/STOP reshape the population)
        if (count > this.stormCount) {
            this.pendingStormSpawns += count - this.stormCount;
            memberLifeRevision++;
        }
        this.stormCount = Math.max(this.stormCount, count);
        if(this.stormCount>=16384)com.iridium126.createmanaindustry.content.allaystorm.DomeTemplate.preloadKeys();
    }

    /** Shared simulation clock in seconds (storm phases/dance bursts + pose paths). */
    public float timeSec() {
        return this.timeSec;
    }

    /** Shared simulation clock from a game-time tick value (see {@link #timeSec}). */
    private static float clockSeconds(long gameTime) {
        return (gameTime & ((1 << 21) - 1)) / 20.0f;
    }

    // ---- storm sync state ----------------------------------------------------

    private boolean stormActive = false;
    private com.iridium126.createmanaindustry.content.allaystorm.StormIdentity stormIdentity;
    public com.iridium126.createmanaindustry.content.allaystorm.StormIdentity identity() { return stormIdentity; }
    private static final int RITUAL_SIZE = 1024;
    private com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Ritual pendingRitual;
    private java.util.List<Vec3> ritualOrigins;

    public void stageRitual(com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Ritual launch) {
        var level = Minecraft.getInstance().level;
        if (level != null && launch.storm().dimension().equals(level.dimension().location())
                && !launch.storm().equals(stormIdentity)) pendingRitual = launch;
    }

    public java.util.List<Vec3> glRitualOrigins() {
        return glRitualScheduled() ? ritualOrigins : java.util.List.of();
    }

    public boolean glRitualScheduled() {
        return ritualOrigins != null && nativeInputs == null && candidateSpawnCursor == 0 && stormSpawnCursor >= RITUAL_SIZE;
    }

    public void retireCommittedRitual(boolean nativePublished) {
        if (ritualOrigins != null && stormSpawnCursor >= RITUAL_SIZE && (nativeInputs == null || nativePublished))
            ritualOrigins = null;
    }
    private int stormEmitId = -1;
    private Vec3 stormAnchor = Vec3.ZERO;

    // ---- continuous chased center (double-snapshot interpolation) -----------
    /**
     * The chased center arrives as {@code ClientboundStormCenterPacket}
     * snapshots every {@code AllayStormManager.CENTER_INTERVAL_TICKS} (20
     * ticks = 1 s). Every frame renders ONE INTERVAL BEHIND the newest
     * snapshot, lerping the last two — the standard entity-sync scheme, and a
     * deterministic function of the packet stream: every client derives the
     * SAME center, so the servo targets stay mutually consistent while the
     * motion is continuous at frame rate. Each client sits ~2 blocks (one
     * interval at the 2 b/s chase speed) behind the server's truth; the hit
     * reach check's +8 margin absorbs that, and every anchor-relative wire
     * coordinate (hit reports, corrections, snapshots) is produced AND
     * consumed against this same interpolated center.
     * <p>
     * A packet that never arrives clamps alpha at 1 — the center freezes for
     * under a second instead of teleporting; the wire's velocity fields are
     * carried for diagnostics and any future extrapolation path.
     */
    private Vec3 center = Vec3.ZERO;
    private float countInterp;

    private double stormRadius = 8.0;

    // ---- frozen growth law + per-frame phase integrals (vortex) -------------
    /**
     * The typhoon's rotation and conveyor phases are INTEGRALS of rates that
     * depend on the radius. The naive {@code rate(R) * timeSec} form re-derives
     * the entire pattern phase whenever R moves — amplified by the accumulated
     * world clock into target teleports and the "whole storm clumps into a
     * blob" collapse (the members cannot track a pattern spinning at
     * {@code dω/dR * dR/dt * timeSec} rad/s, so the servo's time-averaged pull
     * drags everything to the rotation center). The fix ships the FROZEN
     * growth law from the server (state packet, frozen at creation like the
     * seed): with {@code count(t) = count0 + g*t} and the quadratic radius
     * law {@code count = A·R + B·R²}, both phase integrals are CLOSED FORM in
     * the grown radius and {@code ln R} — bounded expressions every client
     * evaluates identically:
     * <pre>
     *   rotPhase  = (SPIN_K/g)·(A·ln(R/R0) + 2B·(R − R0)) + (SPIN_K/Rf)·postSec
     *   convPhase = (rate_i/a_i)·((A·ln(R/R0) + 2B·(R − R0))/(2g) + postSec/(2Rf))
     * </pre>
     * (postSec = the age past the growth window; {@code dt = (A + 2B·R)·dR/g}
     * is what makes both integrals logarithmic). Every term is a bounded
     * quantity — a radius change can only advance the pattern by its
     * physically-correct amount, never teleport it.
     */
    private float stormCreationRadius;
    private float stormFinalRadius;
    private float stormGrowthPerSecond;
    private long stormCreatedAtGameTime;
    /** Raw current gameTime (the post-growth phase terms' age clock). */
    private long gameTimeNow;
    /** Shared rotation phase (radians) — refreshed every {@link #tickClock}. */
    private float stormRotPhase;
    /**
     * Shared conveyor phase scalar (per-member scale rate/a in the shader).
     * ACCEPTED DRIFT: unlike rotPhase this phase cannot be reduced mod
     * anything — the shader multiplies it by a per-member hash-derived
     * rate/aI, so any modulus would teleport every member's circulation
     * phase. The float magnitude grows post-growth at 1/(2Rf) per second;
     * after weeks of uptime the ULP exceeds the per-frame increment and the
     * conveyor quantizes into slow positional jitter (the same documented
     * acceptance as the shared clock's 2^21 wrap). Revisit only if a
     * long-running server reports it (rate-quantized buckets or fp64).
     */
    private float stormConvPhase;
    /** d(convPhase)/dt — drives the conveyor component of the target velocity. */
    private float stormConvRate;
    /** Instantaneous spin rate ω = ±SPIN_K/R_now (the servo's orbital term). */
    private float stormOmegaNow;
    private int pendingStormSpawns = 0;
    private boolean stormHeaderWritten = false;
    /** Emitter id force-expired on the NEXT update dispatch (-1 = none). */
    private int stormKillEmitId = -1;
    /** Server-owned 24-bit storm instance seed (member identity derivation). */
    private int stormSeed = 0;
    /** Total member population of the current storm (alive + dead). */
    private int stormCount = 0;
    public int generatedMemberCount(){return stormCount;}
    /**
     * Generated-population threshold between the two spawn styles: indices
     * BELOW it existed at ACTIVATE time and spawn ANALYTICALLY (settled at
     * their home points — a joining client sees a formed storm); indices AT
     * OR ABOVE it arrived through GROWTH (center-packet deltas) and spawn on
     * the ring outside the visible envelope, flying to their storm positions.
     * Set to the packet count on ACTIVATE; growth only raises stormCount past
     * it. {@code scheduleSpawnRuns} splits its runs at this boundary.
     */
    private int stormAnalyticUpTo = 0;
    /** Server-decided dead members (this client's mirror of the truth). */
    private final it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap motionRevisions = new it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap();
    private final it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap traitRevisions = new it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap();
    private final BitSet stormDead = new BitSet();
    /** True while THIS client is the authority (runs the position readback). */
    private boolean stormAuthority = false;
    private long memberLifeRevision;
    private long positionGeneration;
    public long positionGeneration() { return positionGeneration; }
    private double stormCorrectionHz = 5.0;
    /** Next member index to schedule for spawning (skips dead members). */
    private int stormSpawnCursor = 0;
    private boolean glRecovery;

    // ---- synced player collection (storm repulsion + readback near-test) -----

    /** Scratch for per-frame synced player positions (xyz per player). */
    private float[] playerScratch = new float[ParticleBuffers.MAX_STORM_PLAYERS * 3];
    private float[] playerEyes=new float[ParticleBuffers.MAX_STORM_PLAYERS*3],playerFeet=new float[ParticleBuffers.MAX_STORM_PLAYERS*3];
    private int[] playerIds=new int[ParticleBuffers.MAX_STORM_PLAYERS];
    private final float[] attackEyes=new float[68*4];
    private float[] featherMovements=new float[0];
    public float[] featherMovements(){return featherMovements;}
    public double radius(){return stormRadius;}
    public float[] playerEyes(){return playerEyes;}public float[] playerFeet(){return playerFeet;}public int[] playerIds(){return playerIds;}
    public float[] attackEyes(){return attackEyes;}
    /** Player count uploaded with the last collectSyncedPlayers (pass handoff). */
    private int lastPlayerCount = 0;
    public int lastPlayerCount(){return lastPlayerCount;}

    // ---- public protocol API (called directly by the network handler) -------

    /**
     * Applies a server storm-state packet (ACTIVATE / UPDATE / DEACTIVATE /
     * STOP). Called on the render thread (payload handlers enqueueWork there),
     * which is the thread all storm state lives on — direct mutation is safe.
     * <p>
 * ACTIVATE (also join / dimension change / re-enter range): full restart
 * against the server definition — existing members are expired via the
 * kill path, the dead bitmap replaces the local mirror, and exactly the
 * alive members trickle in with seed-derived identity, so member counts
 * agree across clients and restarts by construction. UPDATE: anchor-only
 * retarget — identity, HP and deaths are preserved (springs retarget);
 * also carries the authority flag and correction rate. The radius and the
 * vortex angular velocity ride NO wire: both paths derive them here from
 * the synced count and seed. DEACTIVATE (out of range) and STOP (storm
 * over): local dispersal; the members compact away on the next update dispatch.
     */
    public void applyStormState(ClientboundStormStatePacket p, net.minecraft.resources.ResourceLocation currentDimension) {
        if (!p.identity().acceptsLifecycle(p.action(), currentDimension, stormIdentity)) return;
        if (p.action() == ClientboundStormStatePacket.ACTION_ACTIVATE) {
            if(!com.iridium126.createmanaindustry.client.allaystorm.visual.StormCenterView.timeline().select(p.identity()))return;
            com.iridium126.createmanaindustry.client.particles.engine.spatial.SpatialQueryRuntime.INSTANCE.beforeStormActivation(this);
            stormIdentity = p.identity();
        }
        if(p.action()==ClientboundStormStatePacket.ACTION_STOP)
            com.iridium126.createmanaindustry.client.allaystorm.visual.StormCenterView.timeline().retire(p.identity());
        if (p.action() != ClientboundStormStatePacket.ACTION_UPDATE) {
            ritualOrigins = p.action() == ClientboundStormStatePacket.ACTION_ACTIVATE
                    && pendingRitual != null && p.identity().equals(pendingRitual.storm())
                    && p.count() >= RITUAL_SIZE && (p.deadBitmap() == null || p.deadBitmap().length == 0)
                    ? pendingRitual.origins() : null;
            pendingRitual = null;
            motionRevisions.clear();
            traitRevisions.clear();
            particles.resetStormInteractions();
            if (nativeInputs != null) nativeInputs.lifecycle(p.action() == ClientboundStormStatePacket.ACTION_ACTIVATE);
        }
        if (positionGeneration != p.generation()) {
            positionGeneration = p.generation();
            StormFeedback.INSTANCE.resetPositionClock();
        }
        applyStormState(p.action(), p.authority(), p.correctionHz(), Vec3.atLowerCornerOf(p.anchor()),
                p.count(), p.stormSeed(), p.creationRadius(), p.finalRadius(), p.growthPerSecond(), p.createdAt(), p.deadBitmap());
    }

    private void applyStormState(int action, boolean authority, double correctionHz,
            Vec3 anchor, int count, int seed,
            float creationRadius, float finalRadius, float growthPerSecond, long createdAt,
            byte[] deadBitmap) {
        switch (action) {
            case ClientboundStormStatePacket.ACTION_ACTIVATE -> {
                ParticleSpace.beginStorm(anchor);
                centerClock.reset();
                StormFeedback.INSTANCE.reset();
                // full restart: expire whatever storm generation is live
                if (this.stormActive && this.stormEmitId >= 0)
                    this.stormKillEmitId = this.stormEmitId;
                // identities may be re-derived against a new seed: stale
                // identity -> slot entries must never serve member-keyed
                // combat origins
                if (particles.initialized())
                    particles.invalidateParticleIdentities();
                this.stormDead.clear();
                memberLifeRevision++;
                if (deadBitmap != null) {
                    byte[] bm = deadBitmap;
                    for (int i = 0; i < bm.length; i++) {
                        int b = bm[i] & 0xFF;
                        for (int bit = 0; bit < 8; bit++)
                            if ((b & (1 << bit)) != 0)
                                this.stormDead.set(i * 8 + bit);
                    }
                }
                this.stormActive = true;
                this.stormAnchor = anchor;
                // the immediate center packet on the server's activation path
                // seeds the interpolation; until then consumers read the raw
                // (block-quantized) anchor
                this.center = anchor;
                this.stormSeed = seed & AllayStormSpec.SEED_MASK_CLIENT;
                // the FROZEN growth law rides the state packet (the phase
                // integrals' constants — identical on every client); the
                // radius derives from the synced count
                this.stormCreationRadius = creationRadius;
                this.stormFinalRadius = finalRadius;
                this.stormGrowthPerSecond = growthPerSecond;
                this.stormCreatedAtGameTime = createdAt;
                this.stormRadius = AllayStormData.vortexRadius(count);
                this.stormCount = count;
                if(count>=16384)com.iridium126.createmanaindustry.content.allaystorm.DomeTemplate.preloadKeys();
                this.stormAnalyticUpTo = count; // everything present at ACTIVATE spawns settled
                this.stormAuthority = authority;
                this.stormCorrectionHz = correctionHz;
                this.stormSpawnCursor = 0;
                this.pendingStormSpawns = Math.max(0, count - this.stormDead.cardinality());
                this.stormHeaderWritten = false;
                com.iridium126.createmanaindustry.client.particles.interaction.ModelInteractionRuntime.INSTANCE.dropHitKeys(); // identities reshuffle
                clearWaveState(); // new generation: live waves are void (server aborts too)
            }
            case ClientboundStormStatePacket.ACTION_UPDATE -> {
                if (!this.stormActive)
                    return;
                this.stormAnchor = anchor;
                // the frozen law is generation-constant, but re-store it anyway
                // (UPDATE is also the config-change propagation path)
                this.stormCreationRadius = creationRadius;
                this.stormFinalRadius = finalRadius;
                this.stormGrowthPerSecond = growthPerSecond;
                this.stormCreatedAtGameTime = createdAt;
                // the radius derives from the current generated count; the
                // per-frame refresh keeps tracking the interpolated count
                this.stormRadius = AllayStormData.vortexRadius(this.stormCount);
                this.stormAuthority = authority;
                this.stormCorrectionHz = correctionHz;
                if (this.stormHeaderWritten && this.stormEmitId >= 0) {
                    // re-pack header so G(t)/springs retarget on the next dispatch
                    float[] h = AllayStormSpec.packedHeader(this.stormRadius, ParticleSpace.storm().local(this.center));
                    h[16 * 4 + 0] = particles.ensurePoofEmitter();
                    particles.header(this.stormEmitId, h);
                }
            }
            case ClientboundStormStatePacket.ACTION_DEACTIVATE, ClientboundStormStatePacket.ACTION_STOP -> {
                centerClock.reset();
                StormFeedback.INSTANCE.reset();
                this.stormIdentity = null;
                // local dispersal; server state is not this side's business
                if (this.stormActive && this.stormEmitId >= 0)
                    this.stormKillEmitId = this.stormEmitId;
                if (particles.initialized())
                    particles.invalidateParticleIdentities();
                this.stormActive = false;
                this.stormAuthority = false;
                this.pendingStormSpawns = 0;
                this.stormHeaderWritten = false;
                this.stormDead.clear();
                this.stormRotPhase = 0f;
                this.stormConvPhase = 0f;
                this.stormConvRate = 0f;
                this.stormOmegaNow = 0f;
                com.iridium126.createmanaindustry.client.particles.interaction.ModelInteractionRuntime.INSTANCE.dropHitKeys();
                clearWaveState(); // members disperse; no wave exists to steer them
            }
            default -> {
            }
        }
    }

    /**
     * Applies a server DAMAGE broadcast for one storm member: the damage/
     * knockback entry goes through the GPU damage queue (matched by MEMBER
     * identity, immune to pool recompaction; the server's death bit forces
     * the corpse unconditionally), the death lands in the spawn-side dead
     * set (a member killed before it spawned on THIS client must never
     * materialize later — see the comment in the body), and a strong short
     * hit-correction slot eases the member to the attacker's exact hit spot.
     * Every active client — the attacker included — runs this identical path.
     */
    public void applyStormDamage(int memberIdx, float damage, float kbX, float kbZ,
            float light, boolean died, Vec3 hitPosition, long gameTime) {
        if (!this.stormActive)
            return;
        if (died && memberIdx >= 0) {
            // The damage queue lives ONE frame — a member killed during the
            // trickle-in / growth window may not exist in the pool yet, so the
            // entry scans past it and dies unheard. Without this mirror the
            // spawn cursor would later materialize that index as a full-HP
            // member the SERVER already counts dead (reports against it are
            // rejected forever — an unkillable ghost). scheduleSpawnRuns'
            // skip loop re-reads stormDead every frame; the bit is idempotent.
            if(!this.stormDead.get(memberIdx))memberLifeRevision++;
            this.stormDead.set(memberIdx);StormCollisionRuntime.dead(memberIdx);
        }
        if(nativeInputs!=null)nativeInputs.damage(memberIdx,damage,kbX,kbZ,light,died);
        else com.iridium126.createmanaindustry.client.particles.interaction.ModelInteractionRuntime.INSTANCE.enqueueDamageEntry(memberIdx,damage,kbX,kbZ,light,ParticleBuffers.DAMAGE_FLAG_MEMBER|(died?ParticleBuffers.DAMAGE_FLAG_DIED:0));
        StormFeedback.INSTANCE.applyHitCorrection(memberIdx, hitPosition, gameTime);
    }

    /** Full storm teardown (level clear/shutdown): forget the emitter id too. */
    public void resetStormState() {
        motionRevisions.clear();
        traitRevisions.clear();
        if(nativeInputs!=null&&stormActive)nativeInputs.lifecycle(false);
        centerClock.reset();
        this.stormIdentity = null;
        pendingRitual = null;
        ritualOrigins = null;
        this.stormActive = false;
        glRecovery=false;
        this.pendingStormSpawns = 0;
        this.stormHeaderWritten = false;
        this.stormEmitId = -1;
        this.stormKillEmitId = -1;
        this.stormDead.clear();
        this.stormAuthority = false;
        this.stormSpawnCursor = 0;
        this.stormCount = 0;
        this.stormAnalyticUpTo = 0;
        StormFeedback.INSTANCE.reset();
        this.center = Vec3.ZERO;
        this.countInterp = 0f;
        this.stormRotPhase = 0f;
        this.stormConvPhase = 0f;
        this.stormConvRate = 0f;
        this.stormOmegaNow = 0f;
        clearWaveState();
    }

    // ---- runCompute skeleton hooks (single reads, never inside loops) --------

    /** True while a storm generation is live (grid pass + spawn scheduling). */
    public boolean active() {
        return this.stormActive;
    }

    /** True while a storm emitter kill is queued for the next update dispatch. */
    public boolean killPending() {
        return this.stormKillEmitId >= 0;
    }

    /** Includes pending kills until the update that retires them commits. */
    public boolean needsStormUpdate() {
        return this.stormActive || this.stormKillEmitId >= 0;
    }

    /** {@code uKillEmit} uniform value: the emitter id to expire, -1 = none (~0u). */
    public int killEmitId() {
        return this.stormKillEmitId;
    }

    /**
     * Shared typhoon phase scalars for the {@code uStormRotPhase} /
     * {@code uStormConvPhase} / {@code uStormConvRate} / {@code uStormOmegaNow}
     * uniforms — the growth-law integrals evaluated once per frame on the CPU
     * (see the field doc). Zero while no storm runs.
     */
    public float rotPhase() {
        return this.stormRotPhase;
    }
    public com.iridium126.createmanaindustry.client.allaystorm.visual.StormVisualFrame visualFrame(long frame,long generation){
        return new com.iridium126.createmanaindustry.client.allaystorm.visual.StormVisualFrame(identity(),frame,generation,timeSec,center(),stormRadius,rotPhase(),convPhase());
    }

    public float convPhase() {
        return this.stormConvPhase;
    }

    public float convRate() {
        return this.stormConvRate;
    }

    public float omegaNow() {
        return this.stormOmegaNow;
    }

    /** 24-bit instance seed for the {@code uStormSeed} emit uniform. */
    public float seed() {
        return this.stormSeed;
    }

    /**
     * Retires the queued kill at the update phase's SUCCESS TAIL (after the
     * pool swap): the just-swapped pool is now the authoritative read source,
     * so every kill target provably compacted away. Until then the pending id
     * keeps the grid pass armed and refires the kill.
     * <p>
     * Also drops the member identity map. update.comp returns on the kill
     * BEFORE its per-frame map rebuild (the early return precedes the memberMap
     * write), so the killed generation's entries persist pointing at pool slots
     * the next compaction hands to other particles — and the rebuild only ever
     * writes PRESENT members, so nothing else removes them. A member-keyed
     * combat spawn (tracking bursts survive a stop) would then resolve a dead
     * member onto a recycled slot. Clearing here is race-free: this frame's
     * emit pass already consumed the map, and the next update rebuilds it
     * before emit reads it again.
     */
    public void retireKill() {
        boolean hadMembers = this.stormActive || this.stormKillEmitId >= 0;
        this.stormKillEmitId = -1;
        if (hadMembers) this.particles.clearMembers();
    }

    /**
     * Storm center (world space) — the INTERPOLATED chased center. Every
     * anchor-relative wire coordinate is produced and consumed against this
     * reference; the raw packet anchor stays internal (fallback until the
     * first center snapshot lands).
     */
    public Vec3 center() {
        return this.center;
    }

    // ---- synced player collection ---------------------------------------------

    /**
     * Collects all living, non-spectator synced
     * players (vanilla entity sync positions) by distance to the storm anchor
     * into {@link #playerScratch}. Every client feeds the SAME player set
     * (others lagged by interpolation), so the repulsion field is
     * near-identical across clients with zero extra packets.
     */
    public int collectSyncedPlayers() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            this.lastPlayerCount = 0;
            return 0;
        }
        int size=mc.level.players().size();if(playerScratch.length<size*3)playerScratch=new float[Integer.highestOneBit(Math.max(1,size*3-1))<<1];
        if(playerEyes.length<playerScratch.length){playerEyes=new float[playerScratch.length];playerFeet=new float[playerScratch.length];playerIds=new int[playerScratch.length/3];}
        boolean featherMotion=com.iridium126.createmanaindustry.client.particles.engine.AllayFeatherGpu.INSTANCE.needsPlayers();
        if(featherMotion&&featherMovements.length<size*4)featherMovements=new float[Math.max(16,size*4)];
        int count=0;for(var p:mc.level.players()){if(!p.isAlive()||p.isSpectator())continue;
            playerScratch[count*3]=ParticleSpace.stagedEffects().localX(p.getX());playerScratch[count*3+1]=ParticleSpace.stagedEffects().localY(p.getBoundingBox().getCenter().y);playerScratch[count*3+2]=ParticleSpace.stagedEffects().localZ(p.getZ());count++;
            int i=count-1;playerEyes[i*3]=ParticleSpace.stagedEffects().localX(p.getX());playerEyes[i*3+1]=ParticleSpace.stagedEffects().localY(p.getEyeY());playerEyes[i*3+2]=ParticleSpace.stagedEffects().localZ(p.getZ());
            playerFeet[i*3]=ParticleSpace.stagedEffects().localX(p.getX());playerFeet[i*3+1]=ParticleSpace.stagedEffects().localY(p.getY());playerFeet[i*3+2]=ParticleSpace.stagedEffects().localZ(p.getZ());playerIds[i]=p.getId();
            if(featherMotion){double dx=p.getX()-p.xo,dz=p.getZ()-p.zo,speed=Math.sqrt(dx*dx+dz*dz)*20;
            featherMovements[i*4]=ParticleSpace.stagedEffects().localX(p.getX());featherMovements[i*4+1]=ParticleSpace.stagedEffects().localY(p.getY());featherMovements[i*4+2]=ParticleSpace.stagedEffects().localZ(p.getZ());
            featherMovements[i*4+3]=p.onGround()&&speed>.1&&speed<32?(float)Math.min(3.5,.7+speed*.15):0;}
        }
        java.util.Arrays.fill(attackEyes,0);for(int slot=0;slot<68;slot++){int id=starfallGpu.lookTarget(slot);var target=id==0?null:mc.level.getEntity(id);if(target!=null&&target.isAlive()){int b=slot*4;attackEyes[b]=ParticleSpace.stagedEffects().localX(target.getX());attackEyes[b+1]=ParticleSpace.stagedEffects().localY(target.getEyeY());attackEyes[b+2]=ParticleSpace.stagedEffects().localZ(target.getZ());attackEyes[b+3]=1;}}
        this.lastPlayerCount = count;
        return count;
    }

    /** Player positions (xyz) from the last {@link #collectSyncedPlayers}. */
    public float[] playerScratch() {
        return this.playerScratch;
    }

    // ---- emit scheduling ---------------------------------------------------------

    /**
     * Storm trickle-in: at most ~60 frames of member batches regardless of
     * population (the swarm assembles over ~1s instead of popping in), SPLIT
     * around the server-reported dead members so each command's member index
     * base + inner (GPU-side) reproduces the server's member numbering
     * exactly — identity stays cross-client. Runs every active frame, not
     * just while trickle-spawning: the first members of frame one draw in
     * this very tick (so the allay atlas must be live BEFORE emission), and the independent section-bit collision runtime retains the full active
     * storm envelope without consuming generic emitter bake slots.
     */
    public void scheduleSpawnRuns(EmitCommandWriter s) {
        if (this.stormActive) {
            particles.prepareAppearance(this.center);
        }
        if (this.stormActive && (this.pendingStormSpawns > 0||nativeInputs!=null&&!stormHeaderWritten)) {
            int id = particles.ensureEmitter(AllayStormSpec.SPEC);
            if (id >= 0) {
                if (!this.stormHeaderWritten) {
                    // Anchor + storm parameters ride the per-id header slots 18/19
                    // (specs stay position-free; this spec dedupes to its own id).
                    // AllayStormSpec owns the slot layout; only the death-chain
                    // emitter id is patched here (MODEL particles poof on expiry).
                    // refreshCenterHeader rewrites the center every frame after
                    // this, so the initial value is just the seed.
                    float[] h = AllayStormSpec.packedHeader(this.stormRadius, ParticleSpace.storm().local(this.center));
                    h[16 * 4 + 0] = particles.ensurePoofEmitter();
                    particles.header(id, h); // uploaded below this frame
                    this.stormEmitId = id;
                    this.stormHeaderWritten = true;
                }
                if(nativeInputs==null)writeSpawnRuns(s.capacity(),(first,count,ring)->s.members(id,count,center,first,ring));
            }
        }
    }
    @FunctionalInterface private interface SpawnRun {boolean write(int first,int count,boolean growth);}
    private void writeSpawnRuns(int capacity,SpawnRun sink){
        if (ritualOrigins != null && stormSpawnCursor == 0 && stormDead.isEmpty()) {
            if (capacity > 0 && sink.write(0, RITUAL_SIZE, true)) {
                stormSpawnCursor = RITUAL_SIZE;
                pendingStormSpawns -= RITUAL_SIZE;
            }
            return;
        }
        int budget=Math.min(pendingStormSpawns,Math.max(capacity,(pendingStormSpawns+59)/60));
        int scheduled=0,runs=0;
        while(scheduled<budget&&runs<capacity&&stormSpawnCursor<stormCount){
            while(stormSpawnCursor<stormCount&&stormDead.get(stormSpawnCursor))stormSpawnCursor++;
            if(stormSpawnCursor>=stormCount)break;
            int first=stormSpawnCursor;
            boolean growth=first>=stormAnalyticUpTo;
            int end=growth?stormCount:Math.min(stormCount,stormAnalyticUpTo);
            while(stormSpawnCursor<end&&!stormDead.get(stormSpawnCursor)&&scheduled+stormSpawnCursor-first<budget)
                stormSpawnCursor++;
            int count=stormSpawnCursor-first;
            if(!sink.write(first,count,growth)){stormSpawnCursor=first;break;}
            scheduled+=count;runs++;
        }
        pendingStormSpawns=stormSpawnCursor>=stormCount?0:pendingStormSpawns-scheduled;
    }

    /**
     * Per-frame (compute phase, before the emitter upload): re-packs the storm
     * emitter header with the INTERPOLATED center so the servo targets ride
     * the continuous chase — snapshots land at 1 Hz, this renders the motion
     * at frame rate. Marks the header dirty for this frame's upload (~1.25 KB,
     * noise). Cheap no-op on every non-storm frame.
     */
    public void refreshCenterHeader() {
        if (!this.stormActive || !this.stormHeaderWritten || this.stormEmitId < 0)
            return;
        float[] h = AllayStormSpec.packedHeader(this.stormRadius, ParticleSpace.storm().local(this.center));
        h[16 * 4 + 0] = particles.ensurePoofEmitter();
        particles.header(this.stormEmitId, h);
    }

    // ---- dive waves (client mirror of the server's wave events) ---------------
    // The wave state is a thin EVENT STAGING layer: everything that defines an
    // attack (seed, fraction, corridor, schedule, target id) arrives in one
    // packet and rides into the GPU as uniforms; per-member engagement is
    // stateless inside the shaders (hash membership + roll-staggered launch +
    // position-derived contact), so there is no per-member client state to
    // sync or heal. The only mutable client-side state is the slot table below
    // (<= 4 live waves), each wave's reported-contact dedupe set, and the
    // shaft's pinned bake anchor with its re-pin hysteresis.

    /** Four major-attack slots followed by 64 independent column slots. */
    public static final int MAX_WAVES = 68;
    /** Corridor waypoints per wave shipped in the packet (GPU uniform budget). */
    public static final int MAX_WAVE_PATH = 6;

    private static final class WaveClient {
        ContactAuthority feedbackIdentity;
        int[] gatherCounts=new int[4];
        boolean alive,simulated;int slotIdx=-1,waveId,targetEntityId;long epoch;
        com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket packet;
        final java.util.BitSet completed=new java.util.BitSet();
        java.util.BitSet effective;
        long effectiveRevision=-1;
        final float[] bounds=new float[6];boolean windowReady;
        int columnSoundMask;boolean startSound,lockSound;
    }
    private final WaveClient[] waveSlots=new WaveClient[MAX_WAVES];
    private final com.iridium126.createmanaindustry.content.allaystorm.StormWaveSlots waveLifecycle = new com.iridium126.createmanaindustry.content.allaystorm.StormWaveSlots(MAX_WAVES);
    private final com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket[] starfallSnapshots=new com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket[MAX_WAVES];
    private final StarfallGpuBuffers starfallGpu=StarfallGpuBuffers.INSTANCE;
    private final com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket[] nativeCollisionWaves=
            new com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket[MAX_WAVES];
    private boolean starfallDirty=true;private String lastHelixAbort="none";
    private int lastGatherId,lastGatherKind,lastGatherAbort;private int[] lastGatherCounts=new int[4];

    public boolean livingMember(int member){return member>=0&&member<stormCount&&!stormDead.get(member);}
    public boolean anyWaveActive(){for(var w:waveSlots)if(w!=null&&w.alive&&!w.packet.abort())return true;return false;}
    public void outer(com.iridium126.createmanaindustry.content.allaystorm.network.StormOuterPacket packet){
        var identity=identity();if(identity==null||!identity.dimension().equals(packet.dimension())||identity.epoch()!=packet.epoch())return;
        starfallGpu.outer(packet);
        if(nativeInputs!=null)nativeInputs.outer(packet);
        if(packet.operation()==1)StormFeedback.INSTANCE.outerReleased(packet);
    }
    public void completeAttack(com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket packet){
        var identity=identity();if(identity==null||!identity.dimension().equals(packet.dimension())||identity.epoch()!=packet.epoch())return;
        var wave=findWaveById(packet.id());if(wave==null)return;
        var delta=java.util.BitSet.valueOf(packet.ranks());delta.andNot(wave.completed);wave.completed.or(delta);
        if(!delta.isEmpty())wave.effectiveRevision=-1;
        if(nativeInputs!=null)nativeInputs.release(wave.slotIdx,wave.packet,delta);
        if(wave.simulated)StormCollisionRuntime.completed(wave.packet,delta.toLongArray());starfallGpu.completed(packet.id(),packet.ranks());starfallDirty=true;
        if(wave.completed.cardinality()==wave.packet.members().length){wave.alive=false;waveLifecycle.complete(wave.waveId);starfallSnapshots[wave.slotIdx]=null;}
    }
    public void applyColumn(com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnPacket p){
        var mc=Minecraft.getInstance();if(mc.level==null||!mc.level.dimension().location().equals(p.dimension()))return;
        boolean replacement=findWaveById(p.id())==null;
        applyWave(p.snapshot(),p);
        var wave=findWaveById(p.id());
        if(replacement&&p.resume()&&wave!=null){starfallGpu.columnWaiting(wave.slotIdx,p.id(),true);wave.lockSound=true;starfallDirty=true;}
    }
    public com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket columnPacket(int id){var wave=findWaveById(id);return wave==null||!wave.packet.column()||wave.packet.abort()?null:wave.packet;}
    public int columnSlot(int id){var wave=findWaveById(id);return wave==null?-1:wave.slotIdx;}
    public java.util.BitSet columnCompleted(int id){var wave=findWaveById(id);return wave==null?new java.util.BitSet():(java.util.BitSet)wave.completed.clone();}
    public void columnRestored(int id,int token){var wave=findWaveById(id);if(wave==null)return;starfallGpu.columnWaiting(wave.slotIdx,id,false);starfallGpu.columnRestoreToken(wave.slotIdx,id,token);starfallDirty=true;}
    public void applyWaveUpdate(StormWaveUpdate update) {
        var wave = findWaveById(update.id());
        if (wave == null || !wave.alive) return;
        var merged = update.merge(wave.packet);
        if (merged != null) applyWave(merged);
    }

    public void applyWave(com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket p){
        applyWave(p,null);
    }
    private void applyWave(com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket p,
                           com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnPacket column){
        if(!stormActive||p.epoch()!=com.iridium126.createmanaindustry.content.allaystorm.StormAttackMembers.epoch(stormCreatedAtGameTime,stormSeed))return;
        var update = waveLifecycle.apply(p, timeSec);
        for (int slot = 0; slot < MAX_WAVES; slot++)
            if (waveLifecycle.packet(slot) == null && waveSlots[slot] != null && waveSlots[slot].alive) {
                waveSlots[slot].alive = false;
                starfallDirty = true;
            }
        if (update == null) return;
        if(nativeInputs!=null)nativeInputs.attack(update.slot(),update.packet(),update.replacement(),column,timeSec);
        WaveClient w = waveSlots[update.slot()];
        if (update.replacement()) {
            w = new WaveClient(); w.slotIdx = update.slot(); waveSlots[update.slot()] = w;
        }
        if(p.event()==0&&!p.abort())StormCollisionRuntime.claimed(update.packet());
        w.packet = update.packet();
        w.effectiveRevision=-1;
        if (p.abort()) {
            if(w.simulated&&(w.packet.helixAttack()||w.packet.dome()||w.packet.column())){var all=new java.util.BitSet();all.set(0,w.packet.members().length);all.andNot(w.completed);StormCollisionRuntime.completed(w.packet,all.toLongArray());}
            if(w.packet.helixAttack()||w.packet.dome()){lastGatherId=w.waveId;lastGatherKind=w.packet.attackType();lastGatherAbort=p.fallbackReason();lastGatherCounts=w.gatherCounts.clone();}
            if (w.packet.helixAttack()) lastHelixAbort = switch(p.fallbackReason()) {
                case 5 -> "blocked"; case 6 -> "target-lost"; case 7 -> "aim-timeout"; case 8 -> "unsafe-route"; default -> "aborted";
            };
            starfallDirty = true;
            return;
        }
        if(p.helixAttack()){java.util.Arrays.fill(w.bounds,0,3,Float.POSITIVE_INFINITY);java.util.Arrays.fill(w.bounds,3,6,Float.NEGATIVE_INFINITY);float pad=p.helix().radius()*1.6f+4;for(int i=0;i<48;i++)for(int axis=0;axis<3;axis++){float v=p.helix().samples()[i*4+axis];w.bounds[axis]=Math.min(w.bounds[axis],v-pad);w.bounds[axis+3]=Math.max(w.bounds[axis+3],v+pad);}}
        w.alive=true;w.waveId=p.waveId();w.epoch=p.epoch();w.targetEntityId=p.targetEntityId();starfallDirty=true;
        if(w.feedbackIdentity==null||w.feedbackIdentity.id()!=w.waveId||w.feedbackIdentity.epoch()!=w.epoch)w.feedbackIdentity=new ContactAuthority(w.waveId,w.epoch);
        if(w.packet.completedRanks().length>0)completeAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket(identity().dimension(),w.epoch,w.waveId,w.packet.completedRanks()));
        StormFeedback.INSTANCE.retireWaveReports();
    }
    private WaveClient findWaveById(int id){for(var w:waveSlots)if(w!=null&&w.alive&&w.waveId==id)return w;return null;}
    public void clearWaveState(){StormRingClient.INSTANCE.clear();StormGeodeClient.INSTANCE.reset();StormFeedback.INSTANCE.clearOuterReports();java.util.Arrays.fill(navigationStats,0);java.util.Arrays.fill(depenetrationStats,0);ColumnSnapshotClient.INSTANCE.clear();StormCollisionRuntime.clearReturns();waveLifecycle.clear();lastHelixAbort="none";lastGatherId=0;lastGatherAbort=0;java.util.Arrays.fill(lastGatherCounts,0);java.util.Arrays.fill(waveSlots,null);java.util.Arrays.fill(starfallSnapshots,null);StormFeedback.INSTANCE.retireWaves();starfallDirty=true;starfallGpu.invalidate();}
    public boolean ringAuthority(){return stormAuthority;}
    public void applyRings(com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormRingPacket packet) {
        StormRingClient.INSTANCE.accept(packet,frame->{if(nativeInputs!=null)nativeInputs.ring(frame,packet.tick());});
    }
    private long columnSoundTick=Long.MIN_VALUE;private int columnSounds;
    public void refreshWaves(){
        waveLifecycle.retire(timeSec);
        starfallGpu.resetUniforms();
        if(columnSoundTick!=gameTimeNow){columnSoundTick=gameTimeNow;columnSounds=0;}
        int soundBudget=2;
        for(int slot=0;slot<MAX_WAVES;slot++){
            var w=waveSlots[slot];if(w==null||!w.alive){starfallSnapshots[slot]=null;continue;}
            if(com.iridium126.createmanaindustry.content.allaystorm.StormAttackMembers.elapsed(timeSec,w.packet.diveUntilSec())>0){if(w.simulated&&!w.packet.abort()&&(w.packet.helixAttack()||w.packet.dome()||w.packet.column())){var all=new java.util.BitSet();all.set(0,w.packet.members().length);all.andNot(w.completed);StormCollisionRuntime.completed(w.packet,all.toLongArray());}w.alive=false;starfallDirty=true;starfallSnapshots[slot]=null;continue;}
            var p=w.packet;starfallSnapshots[slot]=p;
            var mc=Minecraft.getInstance();
            if(!p.column()&&!p.abort()&&mc.level!=null){
                float startAge=com.iridium126.createmanaindustry.content.allaystorm.StormAttackMembers.elapsed(timeSec,p.startSec());
                if(!w.startSound&&startAge>=0){w.startSound=true;if(startAge<.5&&soundBudget>0){soundBudget--;mc.level.playLocalSound(p.crownX(),p.crownY(),p.crownZ(),net.minecraft.sounds.SoundEvents.ALLAY_AMBIENT_WITH_ITEM,net.minecraft.sounds.SoundSource.HOSTILE,.4f,.7f,false);}}
                if(p.event()==com.iridium126.createmanaindustry.content.allaystorm.StormAttack.EVENT_LOCK){float lockAge=com.iridium126.createmanaindustry.content.allaystorm.StormAttackMembers.elapsed(timeSec,p.lockSec());if(!w.lockSound){w.lockSound=true;if(lockAge<.5&&soundBudget>0){soundBudget--;mc.level.playLocalSound(p.centerX(),p.centerY()+p.crownRadius(),p.centerZ(),net.minecraft.sounds.SoundEvents.AMETHYST_BLOCK_CHIME,net.minecraft.sounds.SoundSource.HOSTILE,.45f,1.1f,false);}}
                    float phaseStart=p.helixAttack()?p.helix().thrust():com.iridium126.createmanaindustry.content.allaystorm.AllayDome.warningStart(p.lockSec(),p.crownRadius(),0);float age=com.iridium126.createmanaindustry.content.allaystorm.StormAttackMembers.elapsed(timeSec,phaseStart);if((w.columnSoundMask&1)==0&&age>=0){w.columnSoundMask|=1;if(age<.2&&soundBudget>0){soundBudget--;mc.level.playLocalSound(p.centerX(),p.centerY()+6,p.centerZ(),net.minecraft.sounds.SoundEvents.PLAYER_ATTACK_SWEEP,net.minecraft.sounds.SoundSource.HOSTILE,.3f,1,false);}}
                }
            }
            if(slot<4)starfallGpu.waveUniform(slot,p.waveSeed(),p.startSec(),p.diveUntilSec(),p.waveId(),p.swordTier());
            if(p.column()){w.windowReady=!p.abort();starfallGpu.columnReady(slot,w.windowReady);}
            else if(p.helixAttack()){w.windowReady=!p.abort();}

        }
        StormCollisionRuntime.refresh(stormActive,center,(float)stormRadius,starfallSnapshots);
        if(starfallDirty){starfallGpu.rebuild(starfallSnapshots);starfallDirty=false;}for(var w:waveSlots)if(w!=null&&w.alive&&w.packet.helixAttack())starfallGpu.helixReady(w.slotIdx,w.windowReady);
    }

    /** GPU-confirmed touchdown feedback, merged by column ID and capped per game tick. */
    public void columnTouchSound(int id,float x,float y,float z){
        var w=findWaveById(id);var mc=Minecraft.getInstance();
        if(w==null||!w.packet.column()||w.packet.abort()||w.lockSound||mc.level==null)return;
        w.lockSound=true;
        if(columnSoundTick!=gameTimeNow){columnSoundTick=gameTimeNow;columnSounds=0;}
        if(columnSounds>=2)return;columnSounds++;
        var origin=ParticleSpace.storm();
        mc.level.playLocalSound(origin.x()+(double)x,origin.y()+(double)y,origin.z()+(double)z,net.minecraft.sounds.SoundEvents.AMETHYST_BLOCK_CHIME,net.minecraft.sounds.SoundSource.HOSTILE,.35f,.9f+(w.packet.waveSeed()&7)*.03f,false);
    }


    private final float[] depenetrationStats=new float[6];
    public void depenetrationProgress(int offset,float a,float b,float c,float d){depenetrationStats[offset]=a;depenetrationStats[offset+1]=b;if(offset==0){depenetrationStats[2]=c;depenetrationStats[3]=d;}}
    private final float[] navigationStats=new float[6];
    public void navigationProgress(int offset,float a,float b,float c,float d){navigationStats[offset]=a;navigationStats[offset+1]=b;if(offset==0){navigationStats[2]=c;navigationStats[3]=d;}}
    public boolean domeGather(int id){var w=findWaveById(id);return w!=null&&w.packet.dome();}
    com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket wavePacket(int id){var wave=findWaveById(id);return wave==null||!wave.alive||wave.packet.abort()?null:wave.packet;}
    public void gatherProgress(int id,int[] counts){var w=findWaveById(id);if(w!=null)w.gatherCounts=counts;}
    /** CPU contract stage only; per-member GPU phase is preserved by profile capture. */
    public String profileAttackStages(){
        var out=new StringBuilder();
        for(var w:waveSlots)if(w!=null&&w.alive&&!w.packet.abort()){
            var p=w.packet;out.append(w.waveId).append(':');
            if(p.helixAttack()){
                var h=p.helix();float now=p.startSec()+com.iridium126.createmanaindustry.content.allaystorm.StormAttackMembers.elapsed(timeSec,p.startSec());
                out.append("helix/").append(now<p.assembleSec()?"assemble":!p.locked()?(now<h.charge()?"approach":"charge"):now<h.thrust()?"locked":now<h.finish()?"thrust":"return");
            }else out.append("dome/").append(p.locked()?"locked-contract":"assemble-contract");
            out.append(';');
        }return out.toString();
    }
    public String attackStatus(){
        int domes=0,helices=0,members=0;
        var stages=new StringBuilder();
        for(var w:waveSlots)if(w!=null&&w.alive&&!w.packet.abort()){
            var p=w.packet;members+=p.members().length;
            stages.append("\nStorm #").append(w.waveId).append(": ");
            if(p.helixAttack()){helices++;var h=p.helix();float now=p.startSec()+com.iridium126.createmanaindustry.content.allaystorm.StormAttackMembers.elapsed(timeSec,p.startSec());
                String stage=now<p.assembleSec()?"assemble":!p.locked()?(now<h.charge()?"approach":"charge"):now<h.thrust()?"locked":now<h.finish()?"thrust":"return";
                stages.append("helix ").append(stage).append("; window=").append(w.windowReady?"ready":"pending");
            }else{domes++;stages.append("dome ").append(p.locked()?"contract":"assemble");}
            if((p.helixAttack()||p.dome())&&!p.locked())stages.append("; gather ready/eligible/blocked/unknown=")
                    .append(w.gatherCounts[0]).append('/').append(w.gatherCounts[1]).append('/').append(w.gatherCounts[2]).append('/').append(w.gatherCounts[3]);
            if(p.fallbackReason()!=0)stages.append("; fallback=").append(p.fallbackReason()==1?"too-few":p.fallbackReason()==2?"terrain":p.fallbackReason()==3?"helix-arms":p.fallbackReason()==4?"helix-route":"helix-blocked");
        }
        String navigation=com.iridium126.createmanaindustry.client.gpu.profile.ProfileReportFormat.namedValues(new String[]{"queries","nodes","fallback","reconnect","wait","active"},navigationStats);
        String escape=com.iridium126.createmanaindustry.client.gpu.profile.ProfileReportFormat.namedValues(new String[]{"embedded","corrected","noExit","unknown","wait","distance"},depenetrationStats);
        if(members==0&&navigation.isEmpty()&&escape.isEmpty()&&lastHelixAbort.equals("none")&&lastGatherAbort==0&&!StormCollisionRuntime.active())return "";
        var out=new StringBuilder("Storm live: waves helix/dome=").append(helices).append('/').append(domes)
                .append("; members=").append(members).append("; upload total=").append(com.iridium126.createmanaindustry.client.gpu.profile.ProfileReportFormat.bytes(starfallGpu.uploadedBytes())).append(stages);
        if(!navigation.isEmpty())out.append("\nStorm navigation: ").append(navigation);
        if(!escape.isEmpty())out.append("\nStorm depenetration: ").append(escape);
        if(!lastHelixAbort.equals("none"))out.append("\nStorm last helix abort: ").append(lastHelixAbort);
        if(lastGatherAbort!=0)out.append("\nStorm last gather abort: wave=").append(lastGatherId).append("; kind=").append(lastGatherKind).append("; reason=").append(lastGatherAbort)
                .append("; ready/eligible/blocked/unknown=").append(lastGatherCounts[0]).append('/').append(lastGatherCounts[1]).append('/').append(lastGatherCounts[2]).append('/').append(lastGatherCounts[3]);
        if(domes>0)out.append("\nStorm dome: ").append(starfallGpu.domeResourceStatus());
        if(StormCollisionRuntime.active())out.append('\n').append(StormCollisionRuntime.profilingReport());
        return out.toString();
    }
    public int carrierCount(){int count=0;for(var w:waveSlots)if(w!=null&&w.alive&&!w.packet.abort())count+=w.packet.members().length;return count;}

    public void commitWaves(){starfallGpu.commit();for(var w:waveSlots)if(w!=null&&w.alive){w.simulated=true;}}

    private int candidateSpawnCursor,candidatePendingSpawns;
    public void checkpointSpawnInputs() {candidateSpawnCursor=stormSpawnCursor;candidatePendingSpawns=pendingStormSpawns;}
    public void restoreSpawnInputs() {stormSpawnCursor=candidateSpawnCursor;pendingStormSpawns=candidatePendingSpawns;}

    record FeedbackState(boolean active,boolean authority,double correctionHz,Vec3 center,float time,int players) {}
    FeedbackState feedbackState() {
        return new FeedbackState(stormActive,stormAuthority,stormCorrectionHz,center,timeSec,lastPlayerCount);
    }
    int waveFeedbackMask(Vec3 before,Vec3 after,int player){
        int mask=0;
        for(int slot=0;slot<MAX_WAVES;slot++){
            var wave=waveSlots[slot];if(wave==null||!wave.alive||wave.packet.abort())continue;
            var packet=wave.packet;
            // A moving target can enter and leave the broad-phase box in one
            // tick. Keep the whole swept bound; the GPU tests the true radius.
            boolean candidate;
            if(packet.helixAttack()){
                var b=wave.bounds;
                candidate=packet.locked()&&overlaps(before,after,b[0],b[1],b[2],b[3],b[4],b[5]);
            }else if(packet.column()){
                var p=packet.landings();
                candidate=overlaps(before,after,p[0]-16,p[1]-5,p[2]-16,p[0]+16,p[1]+5,p[2]+16);
            }else{
                double x=packet.centerX(),y=packet.centerY(),z=packet.centerZ(),r=packet.crownRadius()+4;
                candidate=packet.locked()&&overlaps(before,after,x-r,y-3,z-r,x+r,y+r,z+r);
            }
            if(candidate)mask|=slot<4?1<<slot:16;
        }
        boolean outer=nativeInputs==null?starfallGpu.hasOuter():nativeInputs.hasOuter();
        if((stormAuthority&&anyWaveActive())||StormCollisionRuntime.returning()||outer||ColumnSnapshotClient.INSTANCE.restoring())mask|=31;
        return mask;
    }
    private static boolean overlaps(Vec3 a,Vec3 b,double x0,double y0,double z0,double x1,double y1,double z1){
        return Math.max(a.x,b.x)>=x0&&Math.min(a.x,b.x)<=x1
            &&Math.max(a.y,b.y)>=y0&&Math.min(a.y,b.y)<=y1
            &&Math.max(a.z,b.z)>=z0&&Math.min(a.z,b.z)<=z1;
    }
    boolean acceptsContactNow(int id,float hitTime){
        var wave=findWaveById(id);var level=Minecraft.getInstance().level;
        if(wave==null||wave.packet.abort()||level==null||!Float.isFinite(hitTime))return false;
        return com.iridium126.createmanaindustry.content.allaystorm.StormAttackMembers.elapsed(hitTime,wave.packet.startSec())>=0
            &&com.iridium126.createmanaindustry.content.allaystorm.StormAttackMembers.elapsed(hitTime,wave.packet.diveUntilSec())<0;
    }
    public record ContactAuthority(int id,long epoch) {}

    public void attachNativeInputs(com.iridium126.createmanaindustry.client.particles.engine.spatial.StormNativeInputs inputs){
        if(nativeInputs!=null||stormActive)throw new IllegalStateException("Storm input ownership requires an inactive boundary");
        nativeInputs=java.util.Objects.requireNonNull(inputs);
    }
    public void detachNativeInputs(com.iridium126.createmanaindustry.client.particles.engine.spatial.StormNativeInputs inputs){
        if(nativeInputs==inputs)nativeInputs=null;
    }
    public boolean spawnedBeforeFrame(int member) { return member < candidateSpawnCursor; }

    public void interactionStatus(com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Status status) {
        if (!status.storm().equals(identity())) return;
        if (status.revision() <= traitRevisions.get(status.member())) return;
        traitRevisions.put(status.member(), status.revision());
        if (nativeInputs != null) nativeInputs.interactionStatus(status);
        particles.queueStormTraits(status);
    }

    public void interactionMotion(com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Motion motion) {
        if (!motion.storm().equals(identity())) return;
        int member = motion.sample().member();
        if (motion.revision() <= motionRevisions.get(member)) return;
        motionRevisions.put(member, motion.revision());
        if (motion.presence() == com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Motion.REMOVE
                || motion.presence() == com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Motion.RESTORE) {
            boolean remove = motion.presence() == com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Motion.REMOVE;
            if (member >= stormSpawnCursor && member < stormCount && stormDead.get(member) != remove)
                pendingStormSpawns = Math.max(0, pendingStormSpawns + (remove ? -1 : 1));
            this.stormDead.set(member, remove);
            com.iridium126.createmanaindustry.client.allaystorm.lod.StormLodClient.presence(motion.storm(),member,remove);
            memberLifeRevision++;
            StormCollisionRuntime.dead(member);
            if (stormDead.get(member))
                particles.queueStormTraits(
                        new com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Status(
                                motion.storm(), 0, member,
                                com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Traits.NORMAL));
        }
        StormFeedback.INSTANCE.interactionMotion(member, motion.tick());
        StormRingClient.INSTANCE.detach(member);
        StormGeodeClient.INSTANCE.detach(member);
        StormCollisionRuntime.detachReturn(member);
        if (nativeInputs != null) nativeInputs.interactionMotion(motion);
        else particles.queueStormMotion(motion);
        if (motion.teleport()) {
            var point = motion.sample().position();
            StormCollisionRuntime.interactionDestination(point);
        }
    }

    public boolean nativeInputOwned(){return nativeInputs!=null;}
    public boolean glRecovery(){return glRecovery;}
    public void recoverOpenGlSimulation(){
        if(!stormActive)return;
        glRecovery=true;
        stormSpawnCursor=0;
        pendingStormSpawns=stormCount;
        starfallGpu.restartGlState();
        starfallDirty=true;
        if(nativeInputs!=null)nativeInputs.recoverMotions(particles::queueStormMotion);
        if(nativeInputs!=null)nativeInputs.recoverDamage(hit->
                com.iridium126.createmanaindustry.client.particles.interaction.ModelInteractionRuntime.INSTANCE.enqueueDamageEntry(
                        hit.member(),hit.damage(),hit.kbX(),hit.kbZ(),hit.light(),
                        ParticleBuffers.DAMAGE_FLAG_MEMBER|(hit.died()?ParticleBuffers.DAMAGE_FLAG_DIED:0)));
    }
    public int nativeProjectionEmitter(){return stormActive?stormEmitId:-1;}
    public boolean stageNativeCorrection(int member,float x,float y,float z,float arrival,
                                         float vx,float vy,float vz,float strength){
        if(nativeInputs==null)return false;
        nativeInputs.correction(member,x,y,z,arrival,vx,vy,vz,strength);
        return true;
    }
    public void stageNativeColumnRestore(com.iridium126.createmanaindustry.content.allaystorm.network.StormColumnSnapshotPacket packet){
        if(nativeInputs==null)return;
        var wave=findWaveById(packet.id());
        if(wave!=null&&wave.packet.column())nativeInputs.restore(wave.slotIdx,wave.packet,packet);
    }
    public void invalidateNativeTargetEdge(){if(nativeInputs!=null)nativeInputs.invalidateTargetEdge();}
    public void captureNativeTick(long tick,net.minecraft.client.player.LocalPlayer player){
        var inputs=nativeInputs;
        if(inputs==null||!inputs.due())return;
        var capture=com.iridium126.createmanaindustry.client.particles.engine.ClientFrameCapture.INSTANCE;
        long captureStart=capture.collecting()?System.nanoTime():0;
        try{
            tickClock(tick,0);
            if(stormActive){
                for(int i=0;i<waveSlots.length;i++){
                    var wave=waveSlots[i];
                    nativeCollisionWaves[i]=wave!=null&&wave.alive&&!wave.packet.abort()?wave.packet:null;
                }
                StormCollisionRuntime.refresh(true,center,(float)stormRadius,nativeCollisionWaves);
                StormCollisionRuntime.captureForNativeTick();
                boolean launch = ritualOrigins != null && stormSpawnCursor == 0 && stormDead.isEmpty();
                writeSpawnRuns(EmitCommandWriter.LIMIT,inputs::spawn);
                if (launch && stormSpawnCursor == RITUAL_SIZE)
                    for (int i = 0; i < ritualOrigins.size(); i++) inputs.ritualOrigin(i, ritualOrigins.get(i));
                StormGeodeClient.INSTANCE.captureNative(inputs);
            }
            boolean eligible=player!=null&&player.isAlive()&&!player.isSpectator();
            var level=Minecraft.getInstance().level;
            inputs.capture(tick,stormCount,stormSeed,center,(float)stormRadius,stormRotPhase,stormConvPhase,
                    stormConvRate,stormOmegaNow,timeSec,AllayStormSpec.MAX_SPEED,
                    eligible?player:null,eligible?player.getId():0,eligible?player.position().add(0,.5,0):null,
                    level==null?java.util.List.of():level.players(),stormAuthority ? stormCorrectionHz : 0);
            com.iridium126.createmanaindustry.client.particles.engine.spatial.NativeStormSimulation.prepareCapturedInputs();
            if(captureStart!=0)capture.stormInputCaptured(tick,(System.nanoTime()-captureStart)*1e-6);
        }catch(RuntimeException|LinkageError failure){
            inputs.stop(failure.toString());
            com.iridium126.createmanaindustry.CreateManaIndustry.LOGGER.warn(CMILog.STORM + "Native Storm input timeline stopped",failure);
        }
    }
    ContactAuthority contactAuthority(int id) {var wave=findWaveById(id);return wave==null||wave.packet.abort()?null:wave.feedbackIdentity;}
    java.util.BitSet nativeEffectiveRoster(int id){
        var wave=findWaveById(id);
        if(wave==null||wave.packet.abort())return new java.util.BitSet();
        wave.simulated=true;
        if(wave.effectiveRevision==memberLifeRevision)return wave.effective;
        var members=wave.packet.members();
        var effective=new java.util.BitSet(members.length);
        for(int rank=0;rank<members.length;rank++)
            if(!wave.completed.get(rank)&&livingMember(members[rank]))effective.set(rank);
        wave.effective=effective;wave.effectiveRevision=memberLifeRevision;
        return effective;
    }
    void nativeColumnSimulated(int id){var wave=findWaveById(id);if(wave!=null)wave.simulated=true;}
}
