package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.StormAttack;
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
import com.iridium126.createmanaindustry.client.particles.engine.spatial.StormNativeInputs;

/**
 * Render-thread Storm state, scheduling and server feedback policy.
 * Shared-pool resources and dispatch bindings belong to the engine-owned port.
 * Per-member work uses this domain's state and performs no engine discovery.
 */
public final class AllayStormRuntime {
    public static final AllayStormRuntime INSTANCE=new AllayStormRuntime(
            com.iridium126.createmanaindustry.client.particles.engine.StormParticlePorts.engine());

    private final StormParticlePort particles;
    private final StormSimulationBridge simulation = new StormSimulationBridge();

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
                    stormCreationRadius, stormFinalRadius, stormGrowthPerSecond, stormPhaseStartGameTime,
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
        return ritualOrigins != null && simulation.inputs() == null && candidateSpawnCursor == 0 && stormSpawnCursor >= RITUAL_SIZE;
    }

    public void retireCommittedRitual(boolean nativePublished) {
        if (ritualOrigins != null && stormSpawnCursor >= RITUAL_SIZE && (simulation.inputs() == null || nativePublished))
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
    private long stormPhaseStartGameTime;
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
            if (simulation.inputs() != null) simulation.inputs().lifecycle(p.action() == ClientboundStormStatePacket.ACTION_ACTIVATE);
        }
        if (positionGeneration != p.generation()) {
            positionGeneration = p.generation();
            StormFeedback.INSTANCE.resetPositionClock();
        }
        applyStormState(p.action(), p.authority(), p.correctionHz(), Vec3.atLowerCornerOf(p.anchor()),
                p.count(), p.stormSeed(), p.creationRadius(), p.finalRadius(), p.growthPerSecond(), p.phaseStartedAt(), p.deadBitmap());
    }

    private void applyStormState(int action, boolean authority, double correctionHz,
            Vec3 anchor, int count, int seed,
            float creationRadius, float finalRadius, float growthPerSecond, long phaseStartedAt,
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
                this.stormPhaseStartGameTime = phaseStartedAt;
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
                this.stormPhaseStartGameTime = phaseStartedAt;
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
        if(simulation.inputs()!=null)simulation.inputs().damage(memberIdx,damage,kbX,kbZ,light,died);
        else com.iridium126.createmanaindustry.client.particles.interaction.ModelInteractionRuntime.INSTANCE.enqueueDamageEntry(memberIdx,damage,kbX,kbZ,light,ParticleBuffers.DAMAGE_FLAG_MEMBER|(died?ParticleBuffers.DAMAGE_FLAG_DIED:0));
        StormFeedback.INSTANCE.applyHitCorrection(memberIdx, hitPosition, gameTime);
    }

    /** Full storm teardown (level clear/shutdown): forget the emitter id too. */
    public void resetStormState() {
        motionRevisions.clear();
        traitRevisions.clear();
        if(simulation.inputs()!=null&&stormActive)simulation.inputs().lifecycle(false);
        centerClock.reset();
        this.stormIdentity = null;
        pendingRitual = null;
        ritualOrigins = null;
        this.stormActive = false;
        simulation.resetRecovery();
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
        if (this.stormActive && (this.pendingStormSpawns > 0||simulation.inputs()!=null&&!stormHeaderWritten)) {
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
                if(simulation.inputs()==null)writeSpawnRuns(s.capacity(),(first,count,ring)->s.members(id,count,center,first,ring));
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
    /** Four major-attack slots followed by 64 independent column slots. */
    public static final int MAX_WAVES = 68;
    /** Corridor waypoints per wave shipped in the packet (GPU uniform budget). */
    public static final int MAX_WAVE_PATH = 6;

    private final StormClientWaves waves = new StormClientWaves(this);
    private final StarfallGpuBuffers starfallGpu = StarfallGpuBuffers.INSTANCE;
    long memberLifeRevision() { return memberLifeRevision; }
    StormNativeInputs nativeInputs() { return simulation.inputs(); }
    public boolean livingMember(int member){return member>=0&&member<stormCount&&!stormDead.get(member);}
    public boolean ringAuthority(){return stormAuthority;}
    public void applyRings(com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormRingPacket packet) {
        StormRingClient.INSTANCE.accept(packet,frame->{if(simulation.inputs()!=null)simulation.inputs().ring(frame,packet.tick());});
    }

    public boolean anyWaveActive() { return waves.anyWaveActive(); }
    public void outer(com.iridium126.createmanaindustry.content.allaystorm.network.StormOuterPacket packet) { waves.outer(packet); }
    public void completeAttack(com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket packet) { waves.completeAttack(packet); }
    public void applyColumn(com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnPacket p) { waves.applyColumn(p); }
    public com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket columnPacket(int id) { return waves.columnPacket(id); }
    public int columnSlot(int id) { return waves.columnSlot(id); }
    public java.util.BitSet columnCompleted(int id) { return waves.columnCompleted(id); }
    public void columnRestored(int id,int token) { waves.columnRestored(id, token); }
    public void applyWaveUpdate(StormWaveUpdate update) { waves.applyWaveUpdate(update); }
    public void applyWave(com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket p) { waves.applyWave(p); }
    public void clearWaveState() { waves.clearWaveState(); }
    public void refreshWaves() { waves.refreshWaves(); }
    public void columnTouchSound(ParticleSpace origin,int id,float x,float y,float z) { waves.columnTouchSound(origin, id, x, y, z); }
    public void depenetrationProgress(int offset,float a,float b,float c,float d) { waves.depenetrationProgress(offset, a, b, c, d); }
    public void navigationProgress(int offset,float a,float b,float c,float d) { waves.navigationProgress(offset, a, b, c, d); }
    public boolean domeGather(int id) { return waves.domeGather(id); }
    com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket wavePacket(int id) { return waves.wavePacket(id); }
    public void gatherProgress(int id,int[] counts) { waves.gatherProgress(id, counts); }
    public String profileAttackStages() { return waves.profileAttackStages(); }
    public String attackStatus() { return waves.attackStatus(); }
    public int carrierCount() { return waves.carrierCount(); }
    public void commitWaves() { waves.commitWaves(); }
    int waveFeedbackMask(Vec3 before,Vec3 after,int player) { return waves.waveFeedbackMask(before, after, player); }
    boolean acceptsContactNow(int id,float hitTime) { return waves.acceptsContactNow(id, hitTime); }
    public void stageNativeColumnRestore(com.iridium126.createmanaindustry.content.allaystorm.network.StormColumnSnapshotPacket packet) { waves.stageNativeColumnRestore(packet); }
    ContactAuthority contactAuthority(int id) { return waves.contactAuthority(id); }
    java.util.BitSet nativeEffectiveRoster(int id) { return waves.nativeEffectiveRoster(id); }
    void nativeColumnSimulated(int id) { waves.nativeColumnSimulated(id); }

    private int candidateSpawnCursor,candidatePendingSpawns;
    public void checkpointSpawnInputs() {candidateSpawnCursor=stormSpawnCursor;candidatePendingSpawns=pendingStormSpawns;}
    public void restoreSpawnInputs() {stormSpawnCursor=candidateSpawnCursor;pendingStormSpawns=candidatePendingSpawns;}

    record FeedbackState(boolean active,boolean authority,double correctionHz,Vec3 center,float time,int players) {}
    FeedbackState feedbackState() {
        return new FeedbackState(stormActive,stormAuthority,stormCorrectionHz,center,timeSec,lastPlayerCount);
    }
    public record ContactAuthority(int id,long epoch) {}

    public void attachNativeInputs(StormNativeInputs inputs) { simulation.attach(inputs, stormActive); }
    public void detachNativeInputs(StormNativeInputs inputs) { simulation.detach(inputs); }
    public boolean spawnedBeforeFrame(int member) { return member < candidateSpawnCursor; }

    public void interactionStatus(com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Status status) {
        if (!status.storm().equals(identity())) return;
        if (status.revision() <= traitRevisions.get(status.member())) return;
        traitRevisions.put(status.member(), status.revision());
        if (simulation.inputs() != null) simulation.inputs().interactionStatus(status);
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
        StormFormationClient.INSTANCE.detach(member);
        StormCollisionRuntime.detachReturn(member);
        if (simulation.inputs() != null) simulation.inputs().interactionMotion(motion);
        else particles.queueStormMotion(motion);
        if (motion.teleport()) {
            var point = motion.sample().position();
            StormCollisionRuntime.interactionDestination(point);
        }
    }

    public boolean nativeInputOwned(){return simulation.inputs()!=null;}
    public boolean glRecovery(){return simulation.recovering();}
    public void recoverOpenGlSimulation(){
        if(!stormActive)return;
        stormSpawnCursor=0;
        pendingStormSpawns=stormCount;
        starfallGpu.restartGlState();
        waves.invalidateProjection();
        simulation.replay(particles);
    }
    public int nativeProjectionEmitter(){return stormActive?stormEmitId:-1;}
    public boolean stageNativeCorrection(int member,float x,float y,float z,float arrival,
                                         float vx,float vy,float vz,float strength){
        if(simulation.inputs()==null)return false;
        simulation.inputs().correction(member,x,y,z,arrival,vx,vy,vz,strength);
        return true;
    }
    public void invalidateNativeTargetEdge(){if(simulation.inputs()!=null)simulation.inputs().invalidateTargetEdge();}
    public void captureNativeTick(long tick, net.minecraft.client.player.LocalPlayer player) {
        simulation.capture(this, tick, player, stormAuthority ? stormCorrectionHz : 0);
    }

    void captureNativeWorld(StormNativeInputs inputs) {
        waves.captureTerrain();
        boolean launch = ritualOrigins != null && stormSpawnCursor == 0 && stormDead.isEmpty();
        writeSpawnRuns(EmitCommandWriter.LIMIT, inputs::spawn);
        if (launch && stormSpawnCursor == RITUAL_SIZE)
            for (int i = 0; i < ritualOrigins.size(); i++) inputs.ritualOrigin(i, ritualOrigins.get(i));
        StormFormationClient.INSTANCE.captureNative(inputs);
    }
}
