package com.iridium126.createmanaindustry.content.allaystorm;

import at.petrak.hexcasting.api.casting.eval.env.StaffCastEnv;
import at.petrak.hexcasting.api.casting.eval.vm.CastingImage;
import at.petrak.hexcasting.api.casting.eval.vm.CastingVM;
import at.petrak.hexcasting.api.casting.eval.sideeffects.OperatorSideEffect;
import at.petrak.hexcasting.api.casting.mishaps.Mishap;
import at.petrak.hexcasting.api.casting.mishaps.MishapDivideByZero;
import com.iridium126.createmanaindustry.CMIAttachments;
import com.iridium126.createmanaindustry.CMIComponents;
import com.iridium126.createmanaindustry.compat.trickster.anima.BatteryAnima;
import com.iridium126.createmanaindustry.compat.trickster.blunder.PotionBlunder;
import com.iridium126.createmanaindustry.compat.trickster.casting.CastChain;
import com.iridium126.createmanaindustry.compat.trickster.casting.CastChains;
import com.iridium126.createmanaindustry.compat.trickster.fragment.PotionFragment;
import com.iridium126.createmanaindustry.compat.trickster.greattrick.GreatTricks;
import com.iridium126.createmanaindustry.compat.trickster.sharedfate.SharedFateManager;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Request;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Sample;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Samples;
import com.mojang.authlib.GameProfile;
import dev.enjarai.trickster.item.component.EntityStorageComponent;
import dev.enjarai.trickster.item.component.ModComponents;
import dev.enjarai.trickster.spell.Fragment;
import dev.enjarai.trickster.spell.SpellContext;
import dev.enjarai.trickster.spell.exception.blunder.InvalidEntityBlunder;
import dev.enjarai.trickster.spell.execution.ExecutionState;
import dev.enjarai.trickster.spell.execution.TickData;
import dev.enjarai.trickster.spell.execution.source.PlayerSpellSource;
import dev.enjarai.trickster.spell.fragment.EntityFragment;
import dev.enjarai.trickster.spell.fragment.EntityTypeFragment;
import dev.enjarai.trickster.spell.fragment.NumberFragment;
import dev.enjarai.trickster.spell.fragment.VectorFragment;
import dev.enjarai.trickster.spell.mana.SimpleManaPool;
import dev.enjarai.trickster.spell.mana.storage.PoolManaStorage;
import dev.enjarai.trickster.spell.trick.Tricks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@GameTestHolder("createmanaindustry")
@PrefixGameTestTemplate(false)
public final class StormTricksterGameTests {
    private static final String TEMPLATE = "trickster_stock_test";

    @GameTest(template = TEMPLATE)
    public static void stockTricksterUsesCastersMemberSample(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var allay = new EntityTypeFragment(EntityType.ALLAY);
            var target = Tricks.BLOCK_FIND_ENTITY.find(f.context, vector(f.position), List.of(allay)).orElseThrow();
            helper.assertTrue(target.uuid().equals(f.member), "Point selector ignored caster sample");
            helper.assertTrue(Tricks.BLOCK_FIND_ENTITY.find(f.context, vector(f.position), List.of(new EntityTypeFragment(EntityType.COW)))
                    .isEmpty(), "Point selector skipped type check");
            helper.assertTrue(Tricks.RANGE_FIND_ENTITY.run(f.context, vector(f.position), new NumberFragment(3), List.of(allay))
                    .getFirst().uuid().equals(f.member), "Range selector missed GPU member");
            helper.assertTrue(Tricks.RAYCAST_ENTITY.raycast(f.context, Optional.empty(), f.position.add(-2, .3, 0),
                    new Vec3(1, 0, 0), Optional.empty()).orElseThrow().uuid().equals(f.member), "Entity ray missed GPU member");
            var decoded = (EntityFragment) Fragment.fromBytes(target.toBytes());
            helper.assertTrue(Tricks.GET_POSITION.fromEntity(f.context, decoded).vector().equals(vector(f.position).vector()),
                    "Entity reference did not resolve caster sample");
            helper.assertTrue(Math.abs(Tricks.GET_VELOCITY.run(f.context, decoded).vector().x() - .3) < 1e-6,
                    "Velocity did not convert blocks per second to blocks per tick");
            Tricks.ADD_VELOCITY.run(f.context, decoded, vector(new Vec3(.4, 0, 0)));
            helper.assertTrue(Math.abs(Tricks.GET_VELOCITY.run(f.context, decoded).vector().x() - .7) < 1e-6,
                    "Velocity write failed immediate readback");
            helper.assertTrue(Tricks.PREPARE_DISPLACE.run(f.context, decoded).isValid(f.context), "Displacement reference disappeared");
            helper.assertTrue(dev.enjarai.trickster.fleck.FleckPosition.ENDECS.containsKey(
                    com.iridium126.createmanaindustry.compat.trickster.StormFleckPosition.ID), "Storm fleck codec is missing");
            helper.succeed();
        }
    }

    @GameTest(template = TEMPLATE)
    public static void storedSpellReferencesResolveWithoutGpuSamples(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var entity = f.proxy();
            var trickster = (EntityFragment) Fragment.fromBytes(EntityFragment.from(entity).toBytes());
            var codec = at.petrak.hexcasting.api.casting.iota.IotaType.TYPED_CODEC;
            var ops = net.minecraft.nbt.NbtOps.INSTANCE;
            var saved = codec.encodeStart(ops, new at.petrak.hexcasting.api.casting.iota.EntityIota(entity)).getOrThrow();
            long expired = f.level.getGameTime() + StormInteractionSamples.MAX_AGE + 1;
            var requests = new HashMap<UUID, Request>();
            f.samples.dispatch(expired, requests::put);
            requests.clear(); // Discard the earlier exact demand from Fixture.proxy().
            helper.assertTrue(f.samples.get(f.player.getUUID(), 0, f.level.getGameTime()) == null, "Sample did not expire");

            var hex = (at.petrak.hexcasting.api.casting.iota.EntityIota) codec.parse(ops, saved).getOrThrow();
            var proxy = (StormMemberProxy) hex.getEntity(f.level);
            helper.assertTrue(proxy != null && proxy.getUUID().equals(f.member), "Expired EntityIota could not resolve");
            f.player.setPos(proxy.position());
            helper.assertTrue(Tricks.GET_POSITION.fromEntity(f.context, trickster).vector().equals(vector(proxy.position()).vector()),
                    "Expired EntityFragment did not use the same theoretical pose");
            Tricks.ADD_VELOCITY.run(f.context, trickster, vector(new Vec3(.4, 0, 0)));
            var env = new StaffCastEnv(f.player, InteractionHand.MAIN_HAND);
            var motion = at.petrak.hexcasting.common.casting.actions.spells.OpAddMotion.INSTANCE;
            var args = List.of(hex, new at.petrak.hexcasting.api.casting.iota.Vec3Iota(new Vec3(.4, 0, 0)));
            motion.execute(args, env).getEffect().cast(env);
            motion.execute(args, env).getEffect().cast(env);
            helper.assertTrue(env.isEntityInRange(proxy), "Approximate pose failed the original in-range check");
            f.player.setPos(proxy.position().add(256, 0, 0));
            helper.assertTrue(!env.isEntityInRange(proxy), "Approximate pose bypassed the original range check");
            f.samples.dispatch(expired + 2, requests::put);
            helper.assertTrue(requests.isEmpty(), "Resolving or moving the stored references requested a GPU sample");

            var foreign = f.level.getServer().getLevel(net.minecraft.world.level.Level.NETHER);
            helper.assertTrue(foreign != null && hex.getEntity(foreign) == null, "EntityIota crossed dimensions");
            var previousEpoch = new UUID(f.member.getMostSignificantBits(), f.member.getLeastSignificantBits() ^ 1);
            helper.assertTrue(new at.petrak.hexcasting.api.casting.iota.EntityIota(previousEpoch, null).getEntity(f.level) == null,
                    "EntityIota resolved an earlier storm epoch");
            helper.assertTrue(proxy.removeMember(true) && hex.getEntity(f.level) == null && trickster.getEntity(f.context).isEmpty(),
                    "A stored reference resolved a sealed member");
            helper.succeed();
        }
    }

    @GameTest(template = TEMPLATE)
    public static void fourGreatTricksUseGpuMemberState(GameTestHelper helper) {
        try (var f = new Fixture(helper); var ignored = CastChains.enter(f.chain)) {
            var member = f.proxy();
            var target = EntityFragment.from(member);
            var potion = PotionFragment.fromEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 30, 1));
            GreatTricks.TINCTURE_SHAPING.activate(f.context, List.of(target, potion));
            long remaining = BatteryAnima.available(f.player);
            try {
                GreatTricks.TINCTURE_SHAPING.activate(f.context, List.of(target, potion));
                throw new AssertionError("Unchanged potion succeeded");
            } catch (PotionBlunder expected) {
                helper.assertTrue(remaining == BatteryAnima.available(f.player), "Unchanged potion spent Anima");
            }
            member = f.proxy();
            member.tickMemberEffects(true);
            helper.assertTrue(member.getEffect(MobEffects.MOVEMENT_SLOWDOWN).getDuration() == 29, "Potion duration did not tick");
            GreatTricks.SHARED_FATE.activate(f.context, List.of(target));
            helper.assertTrue(SharedFateManager.outgoing(f.level.getServer(), f.player.getUUID()).contains(f.member), "Missing fate edge");
            var mishap = new MishapDivideByZero(Component.literal("1"), Component.literal("0"), "divide");
            new OperatorSideEffect.DoMishap(mishap, new Mishap.Context(null, null))
                    .performEffect(new CastingVM(new CastingImage(), new StaffCastEnv(f.player, InteractionHand.MAIN_HAND)));
            helper.assertTrue(f.proxy().getHealth() == 10, "Mishap did not halve the GPU member's own HP");
            helper.assertTrue(GreatTricks.PARTITION.activate(f.context, List.of(vector(f.position), vector(f.position))).asBoolean(),
                    "Could not create Partition");
            helper.assertTrue(!member.teleportMember(f.player.getUUID(), f.position.add(2, 0, 0)), "Member teleported through Partition");
            helper.assertTrue(GreatTricks.INVERSION.activate(f.context, List.of()).asBoolean(), "Inversion did not enable");
            helper.assertTrue(!GreatTricks.INVERSION.activate(f.context, List.of()).asBoolean(), "Inversion did not disable");
            helper.succeed();
        }
    }

    @GameTest(template = TEMPLATE)
    public static void sealedMemberInAnotherDimensionBecomesARealAllay(GameTestHelper helper) {
        var nether = helper.getLevel().getServer().getLevel(Level.NETHER);
        if (nether == null) throw new AssertionError("GameTest server has no Nether");
        var point = new BlockPos(16, 120, 16);
        nether.getChunkAt(point);
        releaseIntoNether(helper, nether, point);
        helper.succeed();
    }

    private static void releaseIntoNether(GameTestHelper helper, ServerLevel nether, BlockPos point) {
        try (var f = new Fixture(helper)) {
            var member = f.proxy();
            member.changeMember(f.player.getUUID(), () -> member.addEffect(new MobEffectInstance(MobEffects.GLOWING, 120)));
            var target = EntityFragment.from(member);
            var item = new ItemStack(Items.STICK);
            item.set(ModComponents.ENTITY_STORAGE, new EntityStorageComponent(Optional.empty()));
            f.player.getInventory().offhand.set(0, item);
            Tricks.STORE_ENTITY.store(f.context, target);
            nether.setBlockAndUpdate(point, Blocks.AIR.defaultBlockState());
            nether.setBlockAndUpdate(point.above(), Blocks.AIR.defaultBlockState());
            var position = Vec3.atBottomCenterOf(point);
            var context = new SpellContext(f.context.state(), new PlayerSpellSource(f.player) {
                @Override public ServerLevel getWorld() { return nether; }
                @Override public org.joml.Vector3d getPos() { return new org.joml.Vector3d(position.x, position.y, position.z); }
                @Override public PoolManaStorage getManaStorage() { return (PoolManaStorage) f.context.getManaStorage(); }
            }, f.context.data());
            var spawned = new java.util.concurrent.atomic.AtomicReference<net.minecraft.world.entity.Entity>();
            java.util.function.Consumer<net.neoforged.neoforge.event.entity.EntityJoinLevelEvent> capture = event -> {
                if (event.getLevel() == nether && event.getEntity().getUUID().equals(f.member)) spawned.set(event.getEntity());
            };
            var bus = net.neoforged.neoforge.common.NeoForge.EVENT_BUS;
            bus.addListener(capture);
            try {
                var result = Tricks.RELEASE_ENTITY.release(context, vector(position)).orElseThrow();
                var actual = spawned.get();
                helper.assertTrue(result.uuid().equals(f.member), "Cross-dimensional release changed entity UUID");
                helper.assertTrue(actual instanceof net.minecraft.world.entity.animal.allay.Allay
                        && !(actual instanceof StormMemberProxy), "Released entity is missing from the Nether");
                helper.assertTrue(((net.minecraft.world.entity.animal.allay.Allay) actual).hasEffect(MobEffects.GLOWING),
                        "Cross-dimensional release lost the potion");
                helper.assertTrue(!StormMemberProxy.isPaused(f.level, f.member) && !StormMemberProxy.memberAlive(f.level, f.member),
                        "Cross-dimensional release left a resumable member behind");
            } finally {
                bus.unregister(capture);
                if (spawned.get() != null) spawned.get().discard();
            }
        }
    }

    @GameTest(template = TEMPLATE)
    public static void summonedTntUsesTheCastingPlayersSample(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            f.player.getInventory().offhand.set(0, new ItemStack(Items.TNT));
            var summoned = Tricks.SUMMON_TNT.run(f.context, vector(f.position.add(-.5, 0, 0)), Optional.empty());
            var tnt = f.level.getEntity(summoned.uuid());
            if (!(tnt instanceof net.minecraft.world.entity.item.PrimedTnt)) throw new AssertionError("TNT trick did not spawn TNT");
            helper.assertTrue(f.player.getUUID().equals(StormInteractions.spellSource(tnt)), "Trickster lost the casting source");
            try {
                f.level.explode(tnt, tnt.getX(), tnt.getY(), tnt.getZ(), 2, Level.ExplosionInteraction.NONE);
                var hit = f.proxy();
                helper.assertTrue(hit == null || hit.getHealth() < 20, "Exposed member took no damage from summoned TNT");
                helper.succeed();
            } finally {
                tnt.discard();
            }
        }
    }

    @GameTest(template = TEMPLATE)
    public static void storedMemberResumesOnlyOnce(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var target = EntityFragment.from(f.proxy());
            var item = new ItemStack(Items.STICK);
            item.set(ModComponents.ENTITY_STORAGE, new EntityStorageComponent(Optional.empty()));
            f.player.getInventory().offhand.set(0, item);
            Tricks.STORE_ENTITY.store(f.context, target);
            helper.assertTrue(StormMemberProxy.isPaused(f.level, f.member) && target.getEntity(f.context).isEmpty(),
                    "Sealed member remained live");
            var clone = item.copy();
            var released = Tricks.RELEASE_ENTITY.release(f.context, vector(f.position.add(0, 1, 0))).orElseThrow();
            helper.assertTrue(released.uuid().equals(f.member) && f.level.getEntity(f.member) == null
                            && released.getEntity(f.context).isPresent(), "Release did not restore original member");
            f.player.getInventory().offhand.set(0, clone);
            try {
                Tricks.RELEASE_ENTITY.release(f.context, vector(f.position));
                throw new AssertionError("Copied credential released a second member");
            } catch (InvalidEntityBlunder expected) {
                helper.succeed();
            }
        }
    }

    @GameTest(template = "trickster_stock_test")
    public static void partitionStopsBeamAndMemberMelee(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var cell = BlockPos.containing(f.position);
            var bounds = new com.iridium126.createmanaindustry.compat.trickster.partition.PartitionBounds(
                    cell.getX() - 1, cell.getY(), cell.getZ(), cell.getX() + 1, cell.getY() + 2, cell.getZ());
            helper.assertTrue(com.iridium126.createmanaindustry.compat.trickster.partition.PartitionManager.create(f.player, f.chain, bounds),
                    "Could not create Partition");
            var data = f.level.getData(CMIAttachments.STORM_DATA.get());
            var identity = StormIdentity.of(f.level, data);
            var contact = new com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormHitPacket(
                    identity.dimension(), identity.epoch(), 0, 1, f.position.x, f.position.y, f.position.z,
                    (float) f.position.x, (float) f.position.y + .3f, (float) f.position.z);
            float hp = data.hpOf(0);
            helper.assertTrue(StormMelee.attack(f.player, data, identity, contact, new StormMelee.Attempts()) == null
                    && data.hpOf(0) == hp, "Player hit a shielded Storm member");
            // GPU pick distance rounds down in 1/32-block steps. Its inflated hitbox can also
            // protrude past the membrane even though the member's center stays behind it.
            var pick = new com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormHitPacket(
                    identity.dimension(), identity.epoch(), 0, 1, f.position.x, f.position.y + .3, cell.getZ() - .02,
                    (float) f.position.x, (float) f.position.y + .3f, cell.getZ() + .25f);
            helper.assertTrue(StormMelee.attack(f.player, data, identity, pick, new StormMelee.Attempts()) == null
                    && data.hpOf(0) == hp, "Pick point before Partition hid a member across the face");
            var near = new com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormHitPacket(
                    identity.dimension(), identity.epoch(), 0, 1, pick.x(), pick.y(), pick.z(),
                    pick.memberX(), pick.memberY(), cell.getZ() - 1f);
            helper.assertTrue(StormMelee.attack(f.player, data, identity, near, new StormMelee.Attempts()) != null
                    && data.hpOf(0) < hp, "Partition blocked a member on the player's side");
            Vec3 start = f.position.add(0, .5, -1);
            long tick = f.level.getGameTime();
            var columns = new StarfallColumns();
            var roster = java.util.stream.IntStream.range(0, 64).toArray();
            float now = StarfallColumns.clock(tick);
            columns.reserve(new com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnPacket(
                    identity.dimension(), identity.epoch(), 1, false, 0, now - 2, now - 1, now + 1, now + 2, now + 3,
                    (float)f.position.x, (float)f.position.y, (float)f.position.z, 90, 0, 0, 4, roster), new java.util.BitSet());
            float playerHealth = f.player.getHealth();
            helper.assertTrue(columns.contact(f.player, data, identity, 1, identity.epoch(), tick, now, f.position)
                    && f.player.getHealth() == playerHealth, "Storm contact damaged a shielded player");
            var terrain = BlockPos.containing(f.position.add(0, .5, 2));
            f.level.setBlockAndUpdate(terrain, Blocks.STONE.defaultBlockState());
            for (boolean drill : new boolean[] {false, true}) {
                var shot = new StormRingBeam(f.level, start, new Vec3(0, 0, 1), tick, drill);
                helper.assertTrue(Math.abs(shot.shot.distance() - .5) < 1e-5
                        && shot.shot.face() == net.minecraft.core.Direction.NORTH, "Wrong beam impact plane");
                shot.advance(f.level, tick + 2, hit -> { throw new AssertionError("Beam tried to blast terrain across Partition"); });
            }
            helper.succeed();
        }
    }

    private static VectorFragment vector(Vec3 point) {
        return new VectorFragment(new org.joml.Vector3d(point.x, point.y, point.z));
    }

    private static final class Fixture implements AutoCloseable {
        final ServerLevel level;
        final AllayStormData previous;
        final StormInteractionSamples samples;
        final FakePlayer player;
        final Vec3 position;
        final UUID member;
        final SpellContext context;
        final CastChain chain;

        Fixture(GameTestHelper helper) {
            level = helper.getLevel();
            previous = level.getData(CMIAttachments.STORM_DATA.get());
            var data = new AllayStormData();
            data.active = true;
            data.count = 2;
            data.anchor = helper.absolutePos(new BlockPos(1, 1, 1));
            data.stormSeed = level.random.nextInt(1 << 24);
            data.createdAtGameTime = level.getGameTime();
            level.setData(CMIAttachments.STORM_DATA.get(), data);
            var identity = StormIdentity.of(level, data);
            member = new StormInteractionSamples.Member(identity, 0).uuid();
            samples = AllayStormManager.interactionSamples(level);
            samples.reset(identity);
            position = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(1, 1, 1))).add(0, .1, 0);
            player = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "StormTrickster"));
            player.setPos(position.add(0, 0, -1));
            var battery = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse("hexcasting:battery")));
            battery.set(CMIComponents.ANIMA.get(), 220000L);
            player.getInventory().setItem(0, battery);
            var authority = UUID.randomUUID();
            var caster = player.getUUID();
            samples.active(java.util.Set.of(caster, authority), authority);
            var bounds = new AABB(position, position).inflate(16);
            samples.demand(caster, bounds, StormInteractionSamples.EXACT);
            samples.demand(authority, bounds, StormInteractionSamples.EXACT);
            var requests = new HashMap<UUID, Request>();
            long now = level.getGameTime();
            samples.dispatch(now, requests::put);
            samples.accept(caster, new Samples(identity, requests.get(caster).sequence(), now, 0, 1,
                    List.of(new Sample(0, position, new Vec3(6, 0, 0)))), now, index -> true);
            samples.accept(authority, new Samples(identity, requests.get(authority).sequence(), now, 0, 1,
                    List.of(new Sample(0, position.add(5, 0, 0), Vec3.ZERO))), now, index -> true);
            chain = CastChains.attach(new CastChain(), player, this);
            var storage = new PoolManaStorage(SimpleManaPool.getSingleUse(1000000000), level);
            context = new SpellContext(new ExecutionState(List.of()), new PlayerSpellSource(player) {
                @Override public PoolManaStorage getManaStorage() { return storage; }
            }, new TickData());
        }

        StormMemberProxy proxy() { return StormMemberProxy.resolve(level, player.getUUID(), member); }

        @Override public void close() {
            CastChains.release(chain, this);
            var proxy = proxy();
            if (proxy != null) proxy.removeMember(false);
            samples.reset(null);
            level.setData(CMIAttachments.STORM_DATA.get(), previous);
        }
    }
}
