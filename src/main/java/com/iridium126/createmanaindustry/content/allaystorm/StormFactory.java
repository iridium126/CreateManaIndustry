package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.CMIFluids;
import com.iridium126.createmanaindustry.content.burner.AllayBurnerBlock;
import com.iridium126.createmanaindustry.content.burner.AllayBurnerBlockEntity;
import com.simibubi.create.AllBlocks;
import com.simibubi.create.content.kinetics.crank.HandCrankBlockEntity;
import com.simibubi.create.infrastructure.config.AllConfigs;
import java.util.*;
import com.simibubi.create.api.connectivity.ConnectivityHandler;
import com.simibubi.create.content.fluids.tank.FluidTankBlockEntity;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import static com.iridium126.createmanaindustry.content.allaystorm.StormMachine.Kind;

/** One plot. Airborne owns confirmed crank assignments. No inventory or generated power is serialized here. */
final class StormFactory {
    final StormLogistics logistics = new StormLogistics(this);
    final ServerLevel level;
    final StormGeodeSable.Body body;
    final List<StormMachine> machines = new ArrayList<>();
    final Set<BlockPos> natural = new HashSet<>(), locked = new HashSet<>();
    final List<BlockPos> shell;
    final Map<BlockPos, Operator> jobs = new HashMap<>();
    private StormFactorySearch search;
    private StormEnvelope envelope;
    private final int[] extremes = new int[6];
    private List<Kind> demand = List.of();
    private int generation, rpm;
    private boolean dirty, saving;
    private long nextSearch;

    StormFactory(ServerLevel level, StormGeodeSable.Body body, List<BlockPos> shell) {
        this.level = level;
        this.body = body;
        this.shell = shell;
        var tag = body.data();
        for (long pos : tag.getLongArray("NaturalSurface")) natural.add(body.plotAnchor().offset(BlockPos.of(pos)));
        var rows = tag.getList("Machines", 10);
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.getCompound(i);
            int k = row.getInt("Kind"), r = row.getInt("Turn");
            if (k < 0 || k >= Kind.values().length || r < 0 || r >= 4) continue;
            var anchor = body.plotAnchor().offset(BlockPos.of(row.getLong("Anchor")));
            var m = new StormMachine(Kind.values()[k], anchor, Rotation.values()[r]);
            generation = Math.max(generation, m.generation = row.getInt("Generation"));
            if (m.occupied().stream().allMatch(body::owns) && m.support.stream().allMatch(body::owns)
                    && m.intact(level)) machines.add(m);
        }
        rebuild();
    }

    void changed(BlockPos p) {
        saving |= natural.remove(p);
        if (locked.contains(p)) { dirty = true; logistics.wake(); }
        if (search != null && search.affects(p)) search = null;
    }

    void save() {
        var tag = body.data();
        var rows = new ListTag();
        for (var m : machines) {
            var row = new CompoundTag();
            row.putInt("Kind",m.kind.ordinal());
            row.putInt("Turn",m.rotation.ordinal());
            row.putLong("Anchor",m.anchor.subtract(body.plotAnchor()).asLong());
            row.putInt("Generation",m.generation);
            rows.add(row);
        }
        tag.put("Machines",rows);
        tag.putLongArray("NaturalSurface",natural.stream().mapToLong(p -> p.subtract(body.plotAnchor()).asLong()).toArray());
        body.persist(tag);
        saving = false;
    }

    private void rebuild() {
        locked.clear();
        Arrays.fill(extremes,Integer.MIN_VALUE);
        for (var p : shell) include(p);
        for (var m : machines) {
            locked.addAll(m.occupied());
            locked.addAll(m.support);
        }
        for (var p : locked) include(p);
        search = null;
        dirty = false;
    }

    void validate() {
        if (body.removed()) return;
        if (dirty || level.getGameTime() % 20 == 0) {
            if (machines.removeIf(m -> !m.intact(level))) {
                saving = true;
                rebuild();
            }
            dirty = false;
        }
        if (saving) save();
    }

    static boolean compatible(Collection<StormMachine> machines, Kind type) {
        for (var machine : machines) {
            if (machine.kind==Kind.GLASS_LINE && (type==Kind.MIST || type==Kind.MIX)
                    || type==Kind.GLASS_LINE && (machine.kind==Kind.MIX || machine.kind==Kind.MIST)) return false;
        }
        return true;
    }

    List<StormMachine> plan(List<Kind> wanted) {
        if (wanted.isEmpty() || level.getGameTime() < nextSearch) return List.of();
        int speed = AllConfigs.server().kinetics.maxRotationSpeed.get();
        if (search == null || !demand.equals(wanted) || rpm != speed) {
            rpm = speed;
            demand = List.copyOf(wanted);
            if (envelope==null) envelope = new StormEnvelope(shell);
            search = new StormFactorySearch(level, body, shell, natural, locked, wanted, machines, envelope);
        }
        var plan = search.step();
        if (plan.isEmpty() && search.done) nextSearch = level.getGameTime()+20;
        return plan;
    }

    boolean build(List<StormMachine> plan, Runnable release) {
        if (search == null || plan.isEmpty() || body.removed() || body.impact != null) return false;
        for (var m : plan) if (!compatible(machines,m.kind) || !search.exterior(m) || !m.fits(level, body, search.outside, natural, locked)) return false;
        if (plan.size() == 2 && (!compatible(plan,plan.getFirst().kind) || StormFactorySearch.conflicts(plan.getFirst(), plan.getLast()))) return false;
        release.run();
        var before = new LinkedHashMap<BlockPos,BlockState>();
        var placed = new HashMap<BlockPos,BlockState>();
        for (var m : plan) {
            for (var p : m.targets.keySet()) before.put(p,level.getBlockState(p));
            if (m.kind==Kind.GLASS_LINE) {
                for (var p : m.clear) before.put(p,level.getBlockState(p));
                for (var p : m.controllers) before.put(p,level.getBlockState(p));
            }
            if (m.controller != null) before.put(m.controller,level.getBlockState(m.controller));
        }
        boolean committed = false;
        try {
            for (var e : before.entrySet()) if (!e.getValue().isAir()) {
                if (level.getBlockState(e.getKey()) != e.getValue() || !natural.contains(e.getKey())
                        || !level.setBlock(e.getKey(), Blocks.AIR.defaultBlockState(), 18)) return false;
                placed.put(e.getKey(),Blocks.AIR.defaultBlockState());
            }
            for (int pass = 0; pass < 2; pass++) for (var m : plan) for (var e : m.targets.entrySet()) {
                var state = e.getValue();
                if (state.liquid() != (pass == 1)) continue;
                var p = e.getKey();
                if (!level.getBlockState(p).isAir() || !level.setBlock(p,state,m.kind==Kind.GLASS_LINE ? 18 : 2)) return false;
                placed.put(p,state);
            }
            for (var m : plan) if (m.kind==Kind.GLASS_LINE && !StormGlass.configure(level,m)) return false;
            for (var m : plan) if (!StormChain.configure(this,m)) return false;
            for (var e : placed.entrySet()) level.updateNeighborsAt(e.getKey(), e.getValue().getBlock());
            for (var m : plan) if (!m.intact(level)) return false;
            for (var m : plan) if (m.kind == Kind.MIST && !primeTank(level,m)) return false;
            for (var m : plan) {
                m.generation = ++generation;
                machines.add(m);
                natural.removeAll(m.occupied());
            }
            rebuild();
            save();
            committed = true;
            return true;
        } finally {
            if (!committed) {
                for (var p : before.reversed().keySet()) {
                    var actual = level.getBlockState(p);
                    if (actual.isAir() && placed.containsKey(p) || actual == placed.get(p) || placed.containsKey(p) && actual.is(placed.get(p).getBlock()) || AllBlocks.CRUSHING_WHEEL_CONTROLLER.has(actual))
                        level.setBlockAndUpdate(p,before.get(p));
                }
                nextSearch = level.getGameTime()+40;
                search = null;
            }
        }
    }

    static boolean primeTank(ServerLevel level, StormMachine machine) {
        var base = machine.p(-3,-5,0);
        var opposite = machine.p(-1,-5,2);
        var origin = new BlockPos(Math.min(base.getX(),opposite.getX()),base.getY(),Math.min(base.getZ(),opposite.getZ()));
        if (!(level.getBlockEntity(origin) instanceof FluidTankBlockEntity controller)) return false;
        ConnectivityHandler.formMulti(controller);
        var tank = controller.getTankInventory();
        int capacity = 72 * FluidTankBlockEntity.getCapacityMultiplier();
        if (tank.getCapacity() != capacity || !tank.isEmpty()) return false;
        net.minecraft.world.level.material.Fluid fluid = CMIFluids.LIQUID_MEDIA.getSource();
        return tank.fill(new FluidStack(fluid,capacity),IFluidHandler.FluidAction.EXECUTE) == capacity;
    }

    ListTag crankRoster() {
        var list = new ListTag();
        for (var op : jobs.values()) if (op.crank != null && op.valid()) {
            var row = new CompoundTag();
            row.putLong("Port",op.station.port().subtract(body.plotAnchor()).asLong());
            row.putInt("Generation",op.machine.generation);
            row.putInt("Member",op.driver);
            list.add(row);
        }
        return list;
    }

    void restoreCranks(ListTag rows, AllayStormData storm, BitSet reserved, StormMemberReturns.Release release,
                       java.util.function.Consumer<StormArrival.Dispatch> restored, int slots) {
        for (int i=0;i<rows.size() && slots>0;i++) {
            var row = rows.getCompound(i);
            if (!row.contains("Member",3) || !row.contains("Port",4) || !row.contains("Generation",3)) continue;
            int id = row.getInt("Member");
            if (id<0 || id>=storm.count || storm.dead.get(id) || reserved.get(id)) continue;
            var port = body.plotAnchor().offset(BlockPos.of(row.getLong("Port")));
            if (jobs.containsKey(port)) continue;
            find: for (var m : machines) if (m.generation==row.getInt("Generation"))
                for (var station : m.stations) if (station.role()==StormArrival.Role.CRANK && station.port().equals(port)) {
                    var op = new Operator(m,station,storm,reserved,release);
                    if (!op.attach(id)) continue;
                    reserved.set(id);
                    jobs.put(port,op);
                    var task = new StormArrival.Dispatch(id,station.role(),local(port),local(station.seat()),op);
                    task.attached = true;
                    restored.accept(task);
                    slots--;
                    break find;
                }
        }
    }

    void recruit(AllayStormData storm, BitSet reserved, StormMemberReturns.Release release,
                 Predicate<StormArrival.Dispatch> dispatch) {
        recruit(storm,reserved,release,dispatch,false);
    }

    void recruit(AllayStormData storm, BitSet reserved, StormMemberReturns.Release release,
                 Predicate<StormArrival.Dispatch> dispatch, boolean unobserved) {
        for (var machine : machines) for (var station : machine.stations) {
            var port = station.port();
            if (jobs.containsKey(port) || unobserved && station.role()!=StormArrival.Role.CRANK) continue;
            if (station.role() == StormArrival.Role.BURNER && !emptyBurner(port)) continue;
            var op = new Operator(machine,station,storm,reserved,release);
            int id = op.choose();
            if (id < 0) return;
            var task = new StormArrival.Dispatch(id,station.role(),local(port),local(station.seat()),op);
            if (!unobserved && machine.kind == Kind.GLASS_LINE)
                task.entry = local(glassEntry(machine,station));
            if (dispatch.test(task)) jobs.put(port,op);
            else reserved.clear(id);
        }
    }

    private static final Direction[] DIRECTIONS=Direction.values();

    private static int projection(BlockPos p,Direction side) {
        return side.getAxis().choose(p.getX(),p.getY(),p.getZ())*side.getAxisDirection().getStep();
    }

    private void include(BlockPos p) {
        for (var side : DIRECTIONS) extremes[side.ordinal()]=Math.max(extremes[side.ordinal()],projection(p,side));
    }

    // Only on assignment. Stop just beyond the outermost solid along a ray.
    // An unobstructed ray still starts outside the original shell.
    BlockPos glassEntry(StormMachine machine, StormMachine.Station station) {
        var face = machine.rotation.rotate(Direction.WEST);
        var seat = station.seat();
        var best = seat;
        int cost = Integer.MAX_VALUE;
        for (var side : DIRECTIONS) {
            if (side==face.getOpposite()) continue;
            int reach = Math.max(0,extremes[side.ordinal()]-projection(seat,side));
            var pos = seat.mutable();
            int walls=0, distance=0;
            for (int n=1;n<=Math.min(96,reach+2);n++) {
                pos.move(side);
                if (!body.owns(pos) || !level.isLoaded(pos)) break;
                if (!level.getBlockState(pos).isAir()) { walls++; distance=0; }
                else if (n>=reach+1) distance=n;
            }
            if (distance==0) continue;
            int score=walls*32+distance+(side==face ? 0 : 2);
            if (score<cost) {
                cost=score;
                best=seat.relative(side,distance);
            }
        }
        return best;
    }

    Vec3 local(BlockPos p) { return Vec3.atCenterOf(p.subtract(body.plotAnchor())); }

    private boolean emptyBurner(BlockPos p) {
        return level.getBlockState(p).getOptionalValue(AllayBurnerBlock.HEAT_LEVEL)
                .orElse(null) == AllayBurnerBlock.HeatLevel.NONE;
    }

    void power() {
        int speed = AllConfigs.server().kinetics.maxRotationSpeed.get();
        for (var machine : machines) {
            boolean ready = true;
            boolean overloaded = false;
            for (var station : machine.stations) if (station.sign() != 0) {
                var op = jobs.get(station.port());
                if (op == null || op.crank == null || op.crank.isRemoved()) ready = false;
                else overloaded |= op.crank.isOverStressed();
            }
            if (overloaded && !machine.overloaded)
                com.iridium126.createmanaindustry.CreateManaIndustry.LOGGER.debug(
                        "Storm factory stopped by Create stress limit: {} {} {}", body.id(),machine.kind,machine.anchor);
            machine.overloaded = overloaded;
            machine.waitingForCrew = !ready;
            if (machine.kind==Kind.MIST) {
                machine.stats.ticks++;
                if (overloaded) machine.stats.overloaded++;
                else if (!ready) machine.stats.waiting++;
                else if (level.getBlockEntity(machine.nozzle) instanceof
                        com.iridium126.createmanaindustry.content.kinetics.kineticatomizer.KineticAtomizerBlockEntity atomizer
                        && atomizer.isMistActive()) machine.stats.processing++;
                else machine.stats.dry++;
            }
            for (var station : machine.stations) if (station.sign() != 0) {
                var op = jobs.get(station.port());
                if (op != null && op.crank != null && !op.crank.isRemoved())
                    StormCrank.drive(op.crank,ready ? station.speed(speed) : 0,ready ? station.capacity() : 0);
            }
        }
    }

    final class Operator implements StormArrival.Work {
        final StormMachine machine;
        final StormMachine.Station station;
        final AllayStormData storm;
        final BitSet reserved;
        final StormMemberReturns.Release release;
        int driver = -1;
        HandCrankBlockEntity crank;
        AllayBurnerBlockEntity burner;

        Operator(StormMachine machine, StormMachine.Station station, AllayStormData storm,
                 BitSet reserved, StormMemberReturns.Release release) {
            this.machine = machine;
            this.station = station;
            this.storm = storm;
            this.reserved = reserved;
            this.release = release;
        }

        int choose() {
            var ids = StormAttackMembers.selectExact(storm.count,storm.dead,reserved,1,
                    station.port().hashCode() ^ (int)level.getGameTime());
            if (ids.length == 0) return -1;
            reserved.set(ids[0]);
            return ids[0];
        }

        @Override public int replacement(int expired) {
            int id = choose();
            if (id >= 0) free(expired);
            return id;
        }

        private void free(int id) {
            reserved.clear(id);
            if (!storm.dead.get(id) && !body.removed()) release.accept(id,body.position(),2);
        }

        @Override public boolean valid() {
            return !body.removed() && machines.contains(machine) && jobs.get(station.port()) == this
                    && (crank == null || !crank.isRemoved()) && (burner == null || !burner.isRemoved() && burner.stormBound());
        }

        @Override public boolean attach(int member) {
            var p = station.port();
            if (!machine.intact(level)) return false;
            switch (station.role()) {
                case CRANK -> {
                    if (level.getBlockEntity(p) instanceof HandCrankBlockEntity be) {
                        driver = member;
                        crank = be;
                        return true;
                    }
                }
                case BURNER -> {
                    if (emptyBurner(p) && level.setBlockAndUpdate(p,level.getBlockState(p)
                            .setValue(AllayBurnerBlock.HEAT_LEVEL,AllayBurnerBlock.HeatLevel.IDLE))
                            && level.getBlockEntity(p) instanceof AllayBurnerBlockEntity be) {
                        if (AllayStormManager.enterBurner(level,member,body.transform(Vec3.atCenterOf(p)),be)) {
                            burner = be;
                            return true;
                        }
                        if (!be.isRemoved() && be.capturedAllay() == null)
                            level.setBlockAndUpdate(p,level.getBlockState(p)
                                    .setValue(AllayBurnerBlock.HEAT_LEVEL,AllayBurnerBlock.HeatLevel.NONE));
                    }
                }
                default -> {}
            }
            return false;
        }

        @Override public void finish(StormArrival.Result result, int member, Vec3 seat, Vec3 port) {
            if (!jobs.remove(station.port(),this)) return;
            if (burner != null) burner.returnCapture(body.removed() ? Vec3.atCenterOf(storm.anchor) : body.transform(Vec3.atCenterOf(station.port())));
            if (!body.removed()) {
                if (crank != null && !crank.isRemoved()) StormCrank.drive(crank,0);
                if (burner != null && !burner.isRemoved()) burner.releaseStorm();
            }
            free(member);
        }
    }
}
