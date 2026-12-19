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
    private final StormEnvelope envelope;
    private static final class GlassMasks {
        static final StormMachine[] BY_TURN = Arrays.stream(TURNS)
                .map(turn -> new StormMachine(Kind.GLASS_LINE,BlockPos.ZERO,turn)).toArray(StormMachine[]::new);
    }

    private final BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();

    private int glassScore(BlockPos origin, Rotation turn) {
        var mask = GlassMasks.BY_TURN[turn.ordinal()];
        int score=0;
        for (var offset : mask.occupied()) {
            probe.setWithOffset(origin,offset);
            if (locked.contains(probe)) return Integer.MIN_VALUE;
            if (envelope.inside(probe) && mask.targets.containsKey(offset)) score+=1024;
            if (natural.contains(probe)) score--;
        }
        // A forward ray accounts for the new machine too. The exterior flood alone
        // can include an entire hollow geode through one small fissure.
        var face = turn.rotate(Direction.WEST);
        var offset = new BlockPos.MutableBlockPos();
        for (var station : mask.stations) {
            probe.setWithOffset(origin,station.seat());
            if (outside.contains(probe)) score+=80;
            offset.set(station.seat());
            int thickness=0;
            // The flood's three-cell horizontal margin can cross into an unloaded
            // plot chunk. Only actual shell columns count toward wall thickness.
            int depth = switch (face) {
                case WEST -> probe.getX()-x0-3;
                case EAST -> x1-3-probe.getX();
                case NORTH -> probe.getZ()-z0-3;
                case SOUTH -> z1-3-probe.getZ();
                default -> 0;
            };
            for (int n=0;n<depth;n++) {
                probe.move(face);
                offset.move(face);
                if (mask.targets.containsKey(offset) || mask.controllers.contains(offset)
                        || !mask.clear.contains(offset) && (!body.owns(probe) || !level.isLoaded(probe)
                        || !level.getBlockState(probe).isAir())) thickness++;
            }
            score+=thickness==0 ? 160 : -Math.min(80,thickness*12);
        }
        return score;
    }

    private int bestScore = Integer.MIN_VALUE;
    private List<StormMachine> best = List.of();

    StormFactorySearch(ServerLevel level, StormGeodeSable.Body body, Collection<BlockPos> shell,
                       Set<BlockPos> natural, Set<BlockPos> locked, List<Kind> wanted, Collection<StormMachine> existing) {
        this(level,body,shell,natural,locked,wanted,existing,new StormEnvelope(shell));
    }

    StormFactorySearch(ServerLevel level, StormGeodeSable.Body body, Collection<BlockPos> shell,
                       Set<BlockPos> natural, Set<BlockPos> locked, List<Kind> wanted,
                       Collection<StormMachine> existing, StormEnvelope envelope) {
        this.envelope = envelope;
        this.level = level;
        this.body = body;
        this.natural = natural;
        this.locked = locked;
        this.wanted = wanted.stream().filter(k -> StormFactory.compatible(existing,k)).toList();
        anchors = new ArrayList<>(shell);
        for (var m : existing) {
            if (m.kind == Kind.MIX) mixers.add(m);
            if (m.kind == Kind.MIST) mists.add(m);
        }
        if (anchors.isEmpty() || this.wanted.isEmpty()) { done = true; return; }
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
        x1 += 3; y1 += 7; z1 += 3;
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
            if (!best.isEmpty() && index==0 && type!=Kind.MIX && type!=Kind.MIST) return best;
            if (type==Kind.GLASS_LINE) {
                // Search around the cavity center, with a bounded offset to avoid existing machines.
                int n=index/4;
                var turn=TURNS[index%4];
                var center=envelope.center.offset(n%5-2,n/5%5-2,n/25-2);
                var origin=center.subtract(new BlockPos(4,3,3).rotate(turn));
                budget-=15;
                int score=glassScore(origin,turn);
                if (score>bestScore) {
                    var m=new StormMachine(type,origin,turn);
                    if (m.fits(level,body,outside,natural,locked)) {
                        bestScore=score;
                        best=List.of(m);
                    }
                }
                if (++index==125*4) {
                    index=0;
                    kind++;
                    if (!best.isEmpty()) return best;
                }
                continue;
            }
            var anchor = anchors.get(index / 4);
            var turn = TURNS[index % 4];
            if (++index == anchors.size()*4) { index = 0; kind++; }
            var normal = type == Kind.MIX || type == Kind.CRUSH ? turn.rotate(Direction.NORTH) : Direction.UP;
            var front = anchor.relative(normal);
            if (!outside.contains(front) || type!=Kind.MIST && envelope.inside(front)) continue;
            if (type==Kind.MIST) {
                var east=turn.rotate(Direction.EAST);
                var nozzle=anchor.above().relative(east).relative(turn.rotate(Direction.SOUTH));
                if (!outside.contains(nozzle) || envelope.inside(nozzle) || envelope.inside(nozzle.relative(east))) continue;
                // Reject unsupported corners before allocating all 72 tank cells.
                var under=nozzle.below();
                if (!level.getBlockState(under).isSolidRender(level,under)) continue;
                budget-=7;
            }
            var m = new StormMachine(type, anchor, turn);
            // Keep a fan above the surface even on a flat roof. Fill only missing
            // retaining walls, leaving solid natural supports untouched.
            if (m.fan()) for (int x=-1;x<=1;x+=2) {
                var wall=m.p(x,1,1);
                if (outside.contains(wall)) {
                    m.support.remove(wall);
                    m.targets.put(wall,net.minecraft.world.level.block.Blocks.SMOOTH_BASALT.defaultBlockState());
                }
            }
            if (!exterior(m) || !m.fits(level, body, outside, natural, locked)) continue;
            if (type != Kind.MIX && type != Kind.MIST) return List.of(m);
            var other = type == Kind.MIX ? mists : mixers;
            for (var candidate : other) {
                var mist = type == Kind.MIX ? candidate : m;
                var mix = type == Kind.MIX ? m : candidate;
                if (!mist.reaches(mix) || conflicts(mix,mist)) continue;
                int score=0;
                for (var p : mist.targets.keySet()) {
                    if (envelope.inside(p) && com.simibubi.create.AllBlocks.FLUID_TANK.has(mist.targets.get(p))) score+=128;
                    if (natural.contains(p)) score--;
                }
                if (score>bestScore) {
                    bestScore=score;
                    best=candidate.generation>0 ? List.of(m) : List.of(mix,mist);
                }
                break;
            }
            if (type == Kind.MIX) mixers.add(m);
            else mists.add(m);
        }
        if (kind==wanted.size() && !best.isEmpty()) return best;
        done = kind == wanted.size();
        if (done) {
            visited.clear();
            mixers.clear();
            mists.clear();
            outside.clear();
        }
        return List.of();
    }

    boolean exterior(StormMachine m) {
        if (m.kind==Kind.GLASS_LINE || m.kind==Kind.MIST) return true;
        for (var p : m.occupied()) if (envelope.inside(p)) return false;
        return true;
    }

    static boolean conflicts(StormMachine a, StormMachine b) {
        var first = a.occupied();
        var second = b.occupied();
        return !Collections.disjoint(first,second) || !Collections.disjoint(first,b.support)
                || !Collections.disjoint(second,a.support);
    }
}
