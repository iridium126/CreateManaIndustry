package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Rotation;
import static com.iridium126.createmanaindustry.content.allaystorm.StormMachine.Kind;

/** A bounded, resumable flood and mask search. Only the owning level thread reads the plot. */
final class StormFactorySearch {
    private static final Direction[] SIDES = Direction.values();
    private static final Rotation[] TURNS = Rotation.values();
    private final ServerLevel level;
    private final StormGeodeSable.Body body;
    private final Set<BlockPos> natural, locked;
    private final List<BlockPos> anchors;
    private final ArrayDeque<BlockPos> frontier = new ArrayDeque<>();
    final Set<BlockPos> outside = new HashSet<>();
    private final Set<BlockPos> visited = new HashSet<>();
    private final List<StormMachine> mixers = new ArrayList<>(), mists = new ArrayList<>();
    private final List<Kind> wanted;
    private int x0, x1, y0, y1, z0, z1, index, kind;
    boolean done;

    StormFactorySearch(ServerLevel level, StormGeodeSable.Body body, Collection<BlockPos> shell,
                       Set<BlockPos> natural, Set<BlockPos> locked, List<Kind> wanted, Collection<StormMachine> existing) {
        this.level = level;
        this.body = body;
        this.natural = natural;
        this.locked = locked;
        this.wanted = wanted;
        anchors = new ArrayList<>(shell);
        for (var m : existing) {
            if (m.kind == Kind.MIX) mixers.add(m);
            if (m.kind == Kind.MIST) mists.add(m);
        }
        if (anchors.isEmpty() || wanted.isEmpty()) { done = true; return; }
        var a = anchors.getFirst();
        x0 = x1 = a.getX();
        y0 = y1 = a.getY();
        z0 = z1 = a.getZ();
        for (var p : anchors) {
            x0 = Math.min(x0,p.getX()); x1 = Math.max(x1,p.getX());
            y0 = Math.min(y0,p.getY()); y1 = Math.max(y1,p.getY());
            z0 = Math.min(z0,p.getZ()); z1 = Math.max(z1,p.getZ());
        }
        x0 -= 3; y0 -= 3; z0 -= 3;
        x1 += 3; y1 += 3; z1 += 3;
        if ((long)(x1-x0+1)*(y1-y0+1)*(z1-z0+1) > 65536) { done = true; return; }
        for (var p : BlockPos.betweenClosed(x0,y0,z0,x1,y1,z1)) {
            if (p.getX() == x0 || p.getX() == x1 || p.getY() == y0 || p.getY() == y1
                    || p.getZ() == z0 || p.getZ() == z1) enqueue(p.immutable());
        }
    }

    private void enqueue(BlockPos p) {
        if (p.getX() >= x0 && p.getX() <= x1 && p.getY() >= y0 && p.getY() <= y1
                && p.getZ() >= z0 && p.getZ() <= z1 && visited.add(p)) frontier.addLast(p);
    }

    boolean affects(BlockPos p) {
        return p.getX() >= x0 && p.getX() <= x1 && p.getY() >= y0 && p.getY() <= y1
                && p.getZ() >= z0 && p.getZ() <= z1;
    }

    List<StormMachine> step() {
        for (int i = 0; i < 1024 && !frontier.isEmpty(); i++) {
            var p = frontier.removeFirst();
            if (!body.owns(p) || !level.isLoaded(p) || !level.getBlockState(p).isAir()) continue;
            outside.add(p);
            for (var side : SIDES) enqueue(p.relative(side));
        }
        if (!frontier.isEmpty() || done) return List.of();
        for (int budget = 192; budget > 0 && kind < wanted.size(); budget--) {
            Kind type = wanted.get(kind);
            var anchor = anchors.get(index / 4);
            var turn = TURNS[index % 4];
            if (++index == anchors.size()*4) { index = 0; kind++; }
            var normal = type == Kind.MIX || type == Kind.CRUSH ? turn.rotate(Direction.NORTH) : Direction.UP;
            var front = anchor.relative(normal);
            if (!outside.contains(front) && !((type == Kind.WASH || type == Kind.SMELT)
                    && natural.contains(front) && outside.contains(front.above()))) continue;
            var m = new StormMachine(type, anchor, turn);
            if (!m.fits(level, body, outside, natural, locked)) continue;
            if (type != Kind.MIX && type != Kind.MIST) return List.of(m);
            var other = type == Kind.MIX ? mists : mixers;
            for (var candidate : other) {
                var mist = type == Kind.MIX ? candidate : m;
                var mix = type == Kind.MIX ? m : candidate;
                if (!mist.reaches(mix) || conflicts(mix,mist)) continue;
                return candidate.generation > 0 ? List.of(m) : List.of(mix,mist);
            }
            if (type == Kind.MIX) mixers.add(m);
            else mists.add(m);
        }
        done = kind == wanted.size();
        if (done) {
            visited.clear();
            mixers.clear();
            mists.clear();
            outside.clear();
        }
        return List.of();
    }

    static boolean conflicts(StormMachine a, StormMachine b) {
        var first = a.occupied();
        var second = b.occupied();
        return !Collections.disjoint(first,second) || !Collections.disjoint(first,b.support)
                || !Collections.disjoint(second,a.support);
    }
}
