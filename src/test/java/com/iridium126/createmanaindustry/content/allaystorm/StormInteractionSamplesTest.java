package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Request;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Sample;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Samples;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class StormInteractionSamplesTest {
    @Test void containedRequestsShareOnlyTheirOwnSourceAndRespectCadence() {
        index.demand(a, area, StormInteractionSamples.EXACT);
        index.demand(a, area.deflate(1), StormInteractionSamples.PROJECTILE);
        index.warmPlayer(a, area.deflate(2));
        index.warmPlayer(b, area.deflate(2));
        var sent = new HashMap<UUID, Request>();
        assertTrue(index.due(10));
        index.dispatch(10, sent::put);
        assertEquals(List.of(area), sent.get(a).regions());
        assertEquals(List.of(area.deflate(2)), sent.get(b).regions());
        assertFalse(index.due(11));
        assertTrue(index.due(12));
    }

    private final StormIdentity storm = new StormIdentity(ResourceLocation.parse("minecraft:overworld"), 42);
    private final UUID a = new UUID(0, 1), b = new UUID(0, 2);
    private final AABB area = new AABB(-32, -32, -32, 32, 32, 32);
    private final StormInteractionSamples index = new StormInteractionSamples();

    StormInteractionSamplesTest() {
        index.reset(storm);
        index.add(a);
        index.add(b);
        index.authority(a);
    }

    @Test void sourceMissDoesNotBorrowAuthorityAndAuthorityChangeInvalidatesItsOldStream() {
        var first = dispatch(10);
        var atA = new Sample(0, new Vec3(1, 0, 0), Vec3.ZERO);
        var atB = new Sample(0, new Vec3(10, 0, 0), Vec3.ZERO);
        accept(a, first.get(a), 10, 0, 1, atA);
        assertNull(index.get(b, 0, 10));
        assertEquals(atA, index.get(null, 0, 10));
        accept(b, first.get(b), 10, 0, 1, atB);
        var leftHalf = new AABB(0, -1, -1, 2, 1, 1);
        assertEquals(List.of(atA), index.query(a, leftHalf, 16));
        assertTrue(index.query(b, leftHalf, 16).isEmpty());
        assertNull(index.get(a, 0, 17));
        var inFlight = dispatch(12);
        index.authority(b);
        accept(a, inFlight.get(a), 12, 0, 1, atA);
        assertNull(index.get(a, 0, 12));
        assertEquals(atB, index.get(null, 0, 12));
        index.remove(a);
        assertEquals(atB, index.get(a, 0, 12));
        index.reset(new StormIdentity(storm.dimension(), 43));
        index.add(b);
        accept(b, inFlight.get(b), 12, 0, 1, atB);
        assertNull(index.get(b, 0, 12));
    }

    @Test void movingPlayerOnlyWarmsLatestRegionWithoutLosingExactRequests() {
        index.warmPlayer(a, around(100));
        index.demand(a, around(10), StormInteractionSamples.EXACT);
        index.warmPlayer(a, around(101));
        index.warmPlayer(b, around(200));
        var requests = new HashMap<UUID, Request>();
        index.dispatch(10, requests::put);
        assertEquals(List.of(around(10), around(101)), requests.get(a).regions());
        assertEquals(List.of(around(200)), requests.get(b).regions());
    }

    @Test void sparseWarmSkipsOneRoundButMotionAndExactWorkRemainResponsive() {
        var requests = new HashMap<UUID, Request>();
        index.warmPlayer(a, area);
        index.dispatch(10, requests::put);
        assertEquals(128, requests.get(a).limit());
        accept(a, requests.get(a), 10, 0, 1);
        index.warmPlayer(a, area);
        index.demand(a, 41);
        index.dispatch(12, requests::put);
        assertTrue(requests.get(a).regions().isEmpty());
        assertEquals(List.of(41), requests.get(a).members());
        index.warmPlayer(a, area);
        index.dispatch(14, requests::put);
        assertEquals(List.of(area), requests.get(a).regions());
        accept(a, requests.get(a), 14, 0, 1);
        index.warmPlayer(a, area.move(2, 0, 0));
        index.dispatch(16, requests::put);
        assertEquals(List.of(area.move(2, 0, 0)), requests.get(a).regions());
    }

    @Test void truncatedWarmAlternatesNearAndWideWithoutStarvingOtherSources() {
        var requests = new HashMap<UUID, Request>();
        index.warmPlayer(a, area);
        index.dispatch(10, requests::put);
        accept(a, requests.get(a), 10, 0, 0);
        index.warmPlayer(a, area);
        index.dispatch(12, requests::put);
        assertEquals(List.of(new AABB(-8,-8,-8,8,8,8)), requests.get(a).regions());
        index.warmPlayer(a, area);
        index.dispatch(14, requests::put);
        assertEquals(List.of(area), requests.get(a).regions());
        requests.clear();
        for (int tick : new int[]{16, 18}) {
            for (int i = 1; i <= 20; i++) {
                var id = new UUID(0, i);
                index.add(id);
                index.warmPlayer(id, area);
            }
            index.dispatch(tick, requests::put);
        }
        assertEquals(20, requests.size());
    }

    @Test void visualSeedOnlyUsesFreshValidatedRowsFromCurrentAuthority() {
        var first = dispatch(10);
        var sample = new Sample(1, Vec3.ZERO, Vec3.ZERO);
        accept(a, first.get(a), 10, 0, 1, sample);
        accept(b, first.get(b), 10, 0, 1, sample);
        assertEquals(List.of(sample), index.visualSeed(storm, a, Vec3.ZERO, 12).samples());
        assertNull(index.visualSeed(storm, b, Vec3.ZERO, 12));
        assertNull(index.visualSeed(storm, a, new Vec3(33, 0, 0), 12));
        assertNull(index.visualSeed(storm, a, Vec3.ZERO, 17));
        var pending = dispatch(12);
        index.authority(b);
        accept(b, pending.get(b), 12, 0, 1, sample);
        assertNull(index.visualSeed(storm, b, Vec3.ZERO, 12));
        var fresh = dispatch(14);
        accept(b, fresh.get(b), 14, 0, 1, sample);
        assertEquals(14, index.visualSeed(storm, b, Vec3.ZERO, 14).tick());
        index.override(sample, 15, true);
        assertNull(index.visualSeed(storm, b, Vec3.ZERO, 15));
    }

    @Test void dimensionBudgetReservesExactOverflowBeforeNewForecastsAndWarmers() {
        for (int i = 0; i < 12; i++) index.demand(a, around(100 + i), StormInteractionSamples.WARM);
        for (int i = 0; i < 8; i++) index.demand(a, around(200 + i), StormInteractionSamples.PROJECTILE);
        for (int i = 0; i < 18; i++) index.demand(i % 2 == 0 ? a : b, around(i), StormInteractionSamples.EXACT);
        var first = new ArrayList<Request>();
        index.dispatch(10, (ignored, p) -> first.add(p));
        assertEquals(2, first.size());
        assertEquals(16, first.stream().mapToInt(p -> p.regions().size()).sum());
        assertEquals(512, first.stream().mapToInt(Request::limit).sum());
        assertTrue(first.stream().allMatch(p -> p.regions().stream().allMatch(box -> box.minX < 16)));
        index.dispatch(11, (ignored, p) -> fail("Budget repeated on the next tick"));
        var next = new ArrayList<Request>();
        index.dispatch(12, (ignored, p) -> next.add(p));
        assertEquals(2, next.stream().mapToInt(p -> p.regions().size()).sum());
        assertTrue(next.stream().allMatch(p -> p.regions().stream().allMatch(box -> box.minX >= 16)));
    }

    @Test void motionRevisionsRejectOldFramesAndPreserveOtherSourcesUntilTeleport() {
        var first = dispatch(10);
        var left = new Sample(0, new Vec3(1, 0, 0), Vec3.ZERO);
        var right = new Sample(0, new Vec3(7, 0, 0), Vec3.ZERO);
        accept(a, first.get(a), 10, 0, 1, left);
        accept(b, first.get(b), 10, 0, 1, right);
        var older = dispatch(12);
        Vec3 velocity = new Vec3(8, -4, 0);
        long revision = index.override(new Sample(0, left.position(), velocity), 12, false);
        accept(a, older.get(a), 12, revision, 1, left);
        assertEquals(new Sample(0, left.position(), velocity), index.get(a, 0, 12));
        assertEquals(new Sample(0, right.position(), velocity), index.get(b, 0, 12));
        var moved = new Sample(0, new Vec3(22, 6, -1), velocity);
        revision = index.override(moved, 12, true);
        assertEquals(moved, index.get(b, 0, 12));
        var after = dispatch(14);
        accept(a, after.get(a), 14, revision - 1, 1, left);
        assertEquals(moved, index.get(a, 0, 14));
        accept(b, after.get(b), 14, revision, 1, right);
        assertEquals(right, index.get(b, 0, 14));
        index.death(0);
        assertNull(index.get(a, 0, 14));
        assertNull(index.get(b, 0, 14));
    }

    @Test void onlyACompleteRegionEvictsAnUnseenCandidate() {
        var first = dispatch(10);
        var candidate = new Sample(0, new Vec3(-1, -1, -1), Vec3.ZERO);
        accept(a, first.get(a), 10, 0, 1, candidate);
        var partial = dispatch(12);
        accept(a, partial.get(a), 12, 0, 0);
        assertEquals(candidate, index.get(a, 0, 12));
        var complete = dispatch(14);
        accept(a, complete.get(a), 14, 0, 1);
        assertNull(index.get(a, 0, 14));
    }

    @Test void explicitMembersShareTheDimensionBudgetAndIgnoreOldSuspensionFeedback() {
        index.demand(a, 99);
        for (int i = 0; i < 9; i++) index.demand(a, around(i), StormInteractionSamples.EXACT);
        for (int i = 0; i < 9; i++) index.demand(b, i, StormInteractionSamples.TRACKED);
        var requests = new HashMap<UUID, Request>();
        index.dispatch(10, requests::put);
        assertEquals(16, requests.values().stream().mapToInt(Request::slots).sum());
        assertTrue(requests.values().stream().mapToInt(Request::limit).sum() <= 512);
        assertEquals(List.of(99), requests.get(a).members());
        var exact = new Sample(99, new Vec3(10000, 63, 10000), Vec3.ZERO);
        var foreign = new Sample(98, exact.position(), Vec3.ZERO);
        accept(a, requests.get(a), 10, 0, 0, exact, foreign);
        assertEquals(exact, index.get(a, 99, 10));
        assertNull(index.get(a, 98, 10));

        index.demand(a, 99);
        index.dispatch(12, requests::put);
        long sealed = index.deactivate(99);
        var released = new Sample(99, new Vec3(5, 75, 4), Vec3.ZERO);
        assertTrue(index.override(released, 12, true) > sealed);
        accept(a, requests.get(a), 12, 0, 0, exact);
        assertEquals(released, index.get(a, 99, 12));
    }

    @Test void memberIdentityBindsDimensionGenerationAndFullIndex() {
        var member = new StormInteractionSamples.Member(storm, 131071);
        assertEquals(member, StormInteractionSamples.Member.decode(storm, member.uuid()));
        assertNull(StormInteractionSamples.Member.decode(new StormIdentity(storm.dimension(), 43), member.uuid()));
        assertNull(StormInteractionSamples.Member.decode(new StormIdentity(ResourceLocation.parse("minecraft:the_nether"), 42), member.uuid()));
    }

    private AABB around(int x) { return new AABB(x, 0, 0, x + 1, 1, 1); }

    private HashMap<UUID, Request> dispatch(long now) {
        var result = new HashMap<UUID, Request>();
        index.demand(a, area, StormInteractionSamples.EXACT);
        index.demand(b, area, StormInteractionSamples.EXACT);
        index.dispatch(now, result::put);
        assertEquals(2, result.size());
        return result;
    }

    private void accept(UUID user, Request request, long now, long revision, int complete, Sample... samples) {
        index.accept(user, new Samples(storm, request.sequence(), now, revision, complete, List.of(samples)), now, ignored -> true);
    }
}
