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

/** One plot. Structure metadata outlives workers. No inventory or generated power is serialized here. */
final class StormFactory {
    final StormLogistics logistics = new StormLogistics(this);
    final ServerLevel level;
    final StormGeodeSable.Body body;
    final List<StormMachine> machines = new ArrayList<>();
    final Set<BlockPos> natural = new HashSet<>(), locked = new HashSet<>();
    final List<BlockPos> shell;
    final Map<BlockPos, Operator> jobs = new HashMap<>();
    private StormFactorySearch search;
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
        for (var m : machines) {
            locked.addAll(m.occupied());
            locked.addAll(m.support);
        }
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

    List<StormMachine> plan(List<Kind> wanted) {
        if (wanted.isEmpty() || level.getGameTime() < nextSearch) return List.of();
        int speed = AllConfigs.server().kinetics.maxRotationSpeed.get();
        if (search == null || !demand.equals(wanted) || rpm != speed) {
            rpm = speed;
            demand = List.copyOf(wanted);
            search = new StormFactorySearch(level, body, shell, natural, locked, wanted, machines);
        }
        return search.step();
    }

    boolean build(List<StormMachine> plan, Runnable release) {
        if (search == null || plan.isEmpty() || body.removed() || body.impact != null) return false;
        for (var m : plan) if (!m.fits(level, body, search.outside, natural, locked)) return false;
        if (plan.size() == 2 && StormFactorySearch.conflicts(plan.getFirst(), plan.getLast())) return false;
        release.run();
        var before = new LinkedHashMap<BlockPos,BlockState>();
        var placed = new HashMap<BlockPos,BlockState>();
        for (var m : plan) {
            for (var p : m.targets.keySet()) before.put(p,level.getBlockState(p));
            if (m.controller != null) before.put(m.controller,level.getBlockState(m.controller));
        }
        boolean committed = false;
        try {
            for (var e : before.entrySet()) if (!e.getValue().isAir()) {
                if (level.getBlockState(e.getKey()) != e.getValue() || !natural.contains(e.getKey())
                        || !level.setBlock(e.getKey(), Blocks.AIR.defaultBlockState(), 2)) return false;
                placed.put(e.getKey(),Blocks.AIR.defaultBlockState());
            }
            for (int pass = 0; pass < 2; pass++) for (var m : plan) for (var e : m.targets.entrySet()) {
                var state = e.getValue();
                if (state.liquid() != (pass == 1)) continue;
                var p = e.getKey();
                if (!level.getBlockState(p).isAir() || !level.setBlock(p,state,2)) return false;
                placed.put(p,state);
            }
            for (var e : placed.entrySet()) level.updateNeighborsAt(e.getKey(), e.getValue().getBlock());
            for (var m : plan) if (!m.intact(level)) return false;
            for (var m : plan) if (m.kind == Kind.MIST && !primeTank(level,m)) return false;
            for (var m : plan) {
                m.generation = ++generation;
                machines.add(m);
                natural.removeAll(m.targets.keySet());
            }
            rebuild();
            save();
            committed = true;
            return true;
        } finally {
            if (!committed) {
                for (var p : before.reversed().keySet()) {
                    var actual = level.getBlockState(p);
                    if (actual == placed.get(p) || placed.containsKey(p) && actual.is(placed.get(p).getBlock()) || !placed.containsKey(p) && AllBlocks.CRUSHING_WHEEL_CONTROLLER.has(actual))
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

    void recruit(AllayStormData storm, BitSet reserved, StormMemberReturns.Release release,
                 Predicate<StormArrival.Dispatch> dispatch) {
        for (var machine : machines) for (var station : machine.stations) {
            var port = station.port();
            if (jobs.containsKey(port)) continue;
            if (station.role() == StormArrival.Role.BURNER && !emptyBurner(port)) continue;
            var op = new Operator(machine,station,storm,reserved,release);
            int id = op.choose();
            if (id < 0) return;
            var task = new StormArrival.Dispatch(id,station.role(),local(port),local(station.seat()),op);
            if (dispatch.test(task)) jobs.put(port,op);
            else reserved.clear(id);
        }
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
            for (var station : machine.stations) if (station.sign() != 0) {
                var op = jobs.get(station.port());
                if (op != null && op.crank != null && !op.crank.isRemoved())
                    StormCrank.drive(op.crank,ready ? speed*station.sign() : 0);
            }
        }
    }

    final class Operator implements StormArrival.Work {
        final StormMachine machine;
        final StormMachine.Station station;
        final AllayStormData storm;
        final BitSet reserved;
        final StormMemberReturns.Release release;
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
