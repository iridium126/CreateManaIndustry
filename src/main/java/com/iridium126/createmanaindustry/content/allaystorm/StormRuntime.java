package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.BitSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormCenterPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets;
import static com.iridium126.createmanaindustry.content.allaystorm.AllayStormManager.SCAN_INTERVAL_TICKS;
import com.iridium126.createmanaindustry.content.allaystorm.StormAttackScheduler.Wave;

/** State owned by one server level. */
final class StormRuntime {
    final ServerLevel level;
    long orderCounter;
    long authorityGeneration;
    UUID positionSource;
    boolean relayEnabled;

    double correctionHz() { return relayEnabled ? ServerConfig.stormCorrectionHz : 0; }
    int scanCounter = SCAN_INTERVAL_TICKS; // force a scan on the first tick
    boolean nearlyDispersedAwarded;
    // Continuous chased center (NaN = seed from data.anchor on first use);
    // chaseVX/VZ is the current velocity, broadcast for the client stream.
    double chaseX = Double.NaN;
    double chaseZ = Double.NaN;
    double chaseVX;
    double chaseVZ;
    int centerTimer;
    ClientboundStormCenterPacket publishedCenter;
    /** Fractional member accumulator of the growth clock (rate/20 per tick). */
    double growthAcc;
    final Map<UUID, Track> tracks = new HashMap<>();
    final StormPositionRelay relay = new StormPositionRelay();
    final Map<CompletionKey, BitSet> pendingCompletions = new java.util.LinkedHashMap<>();
    final StormInteractionSamples interactions = new StormInteractionSamples();
    StormInteractionPackets.Ritual ritual;
    long disperseAt = Long.MIN_VALUE;
    final Map<Integer, Vec3> dispersalPositions = new HashMap<>();
    final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<StormMemberProxy> spellMembers =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
    long traitRevision;
    final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<StormInteractionPackets.Status> memberTraits =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
    final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<StormInteractionPackets.Motion> recentRestores =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
    /** Live major attacks (<= MAX_WAVES, one per kind and target). */
    final List<Wave> waves = new ArrayList<>();
    final StormAttackDraw draw=new StormAttackDraw();
    final StormMemberRegistry members = new StormMemberRegistry();
    private StormNearbyRoster nearby;

    StormNearbyRoster nearby() {
        if (nearby == null) nearby = new StormNearbyRoster();
        return nearby;
    }

    void clearAttacks() {
        observers.clear();
        nearby = null;
        columns.clear();
        rings.clear();
        columnSnapshots.clear();
        pendingCompletions.clear();
        waves.clear();
        draw.reset();
        members.clear();
        outer.clear();
        returns.clear();
    }
    final StormObservers observers = new StormObservers();
    StormWarehouse warehouse;

    StormWarehouse warehouse(AllayStormData data) {
        if (warehouse == null || !warehouse.owns(data)) {
            if (warehouse != null) warehouse.close();
            warehouse = new StormWarehouse(data, members);
        }
        return warehouse;
    }
    final StormOuterLoop outer=new StormOuterLoop();
    final StormMemberReturns returns=new StormMemberReturns();
    final StarfallColumns columns=new StarfallColumns();
    final StormRings rings=new StormRings();
    final StormChase navigation = new StormChase();
    final StormTerrainHeight terrain;
    final StormStructureController structures;
    final StarfallSnapshotSync columnSnapshots=new StarfallSnapshotSync();
    final StormAttackStats stats=new StormAttackStats();
    int waveIdCounter;

    StormRuntime(ServerLevel level) {
        this.level = level;
        terrain = new StormTerrainHeight(level);
        structures = new StormStructureController(level);
    }

    static final class Track {
        boolean active;
        boolean sky; long skyTick=Long.MIN_VALUE/2;
        boolean authority;
        long gpuReadyUntil = Long.MIN_VALUE;
        long order;
        final StormMelee.Attempts melee = new StormMelee.Attempts();
        final HelixAim helixAim = new HelixAim();
        final StormFormationDelivery formationDelivery = new StormFormationDelivery();
        final StormPositionRelay.Observer observer = new StormPositionRelay.Observer();
        final StormStreamClock positions = new StormStreamClock();
    }

    record CompletionKey(long epoch, int id) {}
}
