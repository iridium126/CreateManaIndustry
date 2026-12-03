package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.CMIAttachments;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.*;
import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.projectile.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.component.FireworkExplosion;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.ProjectileImpactEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

@GameTestHolder("createmanaindustry")
@PrefixGameTestTemplate(false)
public final class StormInteractionGameTests {
    static final String TEMPLATE = "storm_combat_test";

    static final class Fixture implements AutoCloseable {
        final ServerLevel level;
        final AllayStormData saved, data;
        final StormIdentity identity;
        final StormInteractionSamples index;
        final FakePlayer authority, caster;
        final Vec3 start;
        final long tick;

        Fixture(GameTestHelper h) {
            level = h.getLevel();
            tick = level.getGameTime();
            saved = level.getData(CMIAttachments.STORM_DATA.get());
            data = new AllayStormData();
            data.active = true;
            data.count = 8;
            data.stormSeed = level.random.nextInt();
            data.createdAtGameTime = tick;
            level.setData(CMIAttachments.STORM_DATA.get(), data);
            identity = StormIdentity.of(level, data);
            index = AllayStormManager.interactionSamples(level);
            index.reset(identity);
            start = Vec3.atBottomCenterOf(h.absolutePos(new BlockPos(1, 3, 3)));
            authority = player("StormAuthority");
            caster = player("StormCaster");
        }

        private FakePlayer player(String name) {
            var player = new FakePlayer(level, new GameProfile(UUID.randomUUID(), name));
            player.setPos(start.add(-1, 0, 0));
            index.add(player.getUUID());
            return player;
        }

        Vec3 target(int x) { return start.add(x, -.25, 0); }

        void sample(List<Sample> reference, List<Sample> own) {
            var requests = new HashMap<UUID, Request>();
            var bounds = new AABB(start, start).inflate(24);
            index.authority(authority.getUUID());
            index.demand(authority.getUUID(), bounds, 0);
            index.demand(caster.getUUID(), bounds, 0);
            index.dispatch(tick, requests::put);
            accept(authority, requests.get(authority.getUUID()), reference);
            accept(caster, requests.get(caster.getUUID()), own);
        }

        private void accept(FakePlayer player, Request request, List<Sample> samples) {
            index.accept(player.getUUID(), new Samples(identity, request.sequence(), tick, 0, 1, samples), tick,
                    member -> member >= 0 && member < data.count && !data.dead.get(member));
        }

        Arrow arrow(int pierce) {
            var bow = new ItemStack(Items.CROSSBOW);
            if (pierce > 0) bow.enchant(level.registryAccess().registryOrThrow(Registries.ENCHANTMENT)
                    .getHolderOrThrow(Enchantments.PIERCING), pierce);
            var arrow = new Arrow(level, start.x, start.y, start.z, new ItemStack(Items.ARROW), bow);
            arrow.setBaseDamage(1);
            return launch(arrow, 5);
        }

        <T extends Projectile> T launch(T projectile, double speed) {
            projectile.setOwner(caster);
            projectile.setPos(start);
            projectile.setDeltaMovement(speed, 0, 0);
            projectile.setNoGravity(true);
            return projectile;
        }

        @Override public void close() {
            level.setData(CMIAttachments.STORM_DATA.get(), saved);
            index.reset(null);
        }
    }

    static Sample at(int member, Vec3 position) { return new Sample(member, position, Vec3.ZERO); }

    @GameTest(template = TEMPLATE)
    public static void stormArrowUsesLaunchSourceAndFallback(GameTestHelper h) {
        try (var f = new Fixture(h)) {
            f.sample(List.of(at(0, f.target(3)), at(1, f.target(2))), List.of(at(0, f.target(3).add(0, 0, 5))));
            f.arrow(0).tick();
            h.assertTrue(f.data.hp.isEmpty(), "Active launch source borrowed authority positions");
            f.index.remove(f.caster.getUUID());
            f.arrow(0).tick();
            h.assertTrue(f.data.hpOf(1) < 20 && f.data.hpOf(0) == 20, "Fallback missed authority's nearest member");
        }
        h.succeed();
    }

    @GameTest(template = TEMPLATE)
    public static void stormArrowRespectsVanillaOcclusion(GameTestHelper h) {
        try (var f = new Fixture(h)) {
            f.sample(List.of(), List.of(at(0, f.target(4))));
            var wall = BlockPos.containing(f.start.add(2, 0, 0));
            f.level.setBlockAndUpdate(wall, Blocks.STONE.defaultBlockState());
            f.arrow(0).tick();
            h.assertTrue(f.data.hp.isEmpty(), "Arrow hit GPU member through a block");
            f.level.setBlockAndUpdate(wall, Blocks.AIR.defaultBlockState());
            var entity = EntityType.ALLAY.create(f.level);
            entity.setPos(f.target(2));
            f.level.addFreshEntity(entity);
            try {
                f.arrow(0).tick();
                h.assertTrue(entity.getHealth() < 20 && f.data.hp.isEmpty(), "Arrow skipped nearer real entity");
            } finally { entity.discard(); }
            f.arrow(0).tick();
            h.assertTrue(f.data.hpOf(0) < 20, "Arrow missed unoccluded GPU member");
        }
        h.succeed();
    }

    @GameTest(template = TEMPLATE)
    public static void stormPiercingArrowHitsBothMembersOnce(GameTestHelper h) {
        try (var f = new Fixture(h)) {
            f.sample(List.of(), List.of(at(0, f.target(2)), at(1, f.target(4))));
            var arrow = f.arrow(2);
            int[] hits = new int[2];
            Consumer<LivingIncomingDamageEvent> listener = event -> {
                if (event.getSource().getDirectEntity() == arrow && event.getEntity() instanceof StormMemberProxy proxy)
                    hits[proxy.member().index()]++;
            };
            NeoForge.EVENT_BUS.addListener(listener);
            try { arrow.tick(); }
            finally { NeoForge.EVENT_BUS.unregister(listener); }
            h.assertTrue(hits[0] == 1 && hits[1] == 1 && f.data.hpOf(0) < 20 && f.data.hpOf(1) < 20,
                    "Vanilla piercing exclusions lost GPU member identity");
        }
        h.succeed();
    }

    @GameTest(template = TEMPLATE)
    public static void stormTridentCancellationAndDeath(GameTestHelper h) {
        try (var f = new Fixture(h)) {
            f.sample(List.of(), List.of(at(0, f.target(3))));
            Consumer<ProjectileImpactEvent> cancel = event -> {
                if (event.getProjectile() instanceof ThrownTrident) event.setCanceled(true);
            };
            NeoForge.EVENT_BUS.addListener(cancel);
            try { f.launch(new ThrownTrident(f.level, f.caster, new ItemStack(Items.TRIDENT)), 5).tick(); }
            finally { NeoForge.EVENT_BUS.unregister(cancel); }
            h.assertTrue(f.data.hp.isEmpty(), "Canceled impact still damaged member");
            f.data.hp.put(0, 3);
            f.launch(new ThrownTrident(f.level, f.caster, new ItemStack(Items.TRIDENT)), 5).tick();
            h.assertTrue(f.data.dead.get(0) && !f.data.hp.containsKey(0) && f.index.get(f.caster.getUUID(), 0, f.tick) == null,
                    "Trident kill did not retire HP and source index");
        }
        h.succeed();
    }

    @GameTest(template = TEMPLATE)
    public static void stormPiercingIdentityChangesWithGeneration(GameTestHelper h) {
        Arrow arrow;
        try (var f = new Fixture(h)) {
            f.sample(List.of(), List.of(at(0, f.target(2))));
            arrow = f.arrow(2);
            arrow.tick();
            h.assertTrue(f.data.hpOf(0) < 20, "Piercing arrow missed the initial member");
        }
        try (var f = new Fixture(h)) {
            f.sample(List.of(at(0, f.target(2))), List.of());
            arrow.setPos(f.start);
            arrow.setDeltaMovement(5, 0, 0);
            arrow.tick();
            h.assertTrue(f.data.hpOf(0) < 20, "Arrow reused the old generation's piercing exclusion");
        }
        h.succeed();
    }

    @GameTest(template = TEMPLATE)
    public static void stormFireballSharesDirectAndAreaProxy(GameTestHelper h) {
        try (var f = new Fixture(h)) {
            f.sample(List.of(), List.of(at(0, f.target(1)), at(1, f.target(1).add(0, 0, .9))));
            var projectile = f.launch(new LargeFireball(f.level, f.caster, Vec3.ZERO, 1), 3);
            var direct = new ArrayList<StormMemberProxy>();
            var area = new ArrayList<StormMemberProxy>();
            Consumer<ProjectileImpactEvent> impact = event -> {
                if (event.getProjectile() == projectile && event.getRayTraceResult() instanceof EntityHitResult hit
                        && hit.getEntity() instanceof StormMemberProxy proxy) direct.add(proxy);
            };
            Consumer<ExplosionEvent.Detonate> explosion = event -> {
                for (var entity : event.getAffectedEntities()) if (entity instanceof StormMemberProxy proxy) area.add(proxy);
            };
            NeoForge.EVENT_BUS.addListener(impact);
            NeoForge.EVENT_BUS.addListener(explosion);
            try { projectile.tick(); }
            finally {
                NeoForge.EVENT_BUS.unregister(impact);
                NeoForge.EVENT_BUS.unregister(explosion);
            }
            h.assertTrue(direct.size() == 1 && area.stream().anyMatch(proxy -> proxy == direct.getFirst()),
                    "Fireball direct and area stages used different proxies");
            h.assertTrue(f.data.hpOf(0) < 20 && f.data.hpOf(1) < 20, "Fireball missed direct or area damage");
        }
        h.succeed();
    }

    @GameTest(template = TEMPLATE)
    public static void stormSplashAndFireworkUseVanillaFalloff(GameTestHelper h) {
        try (var f = new Fixture(h)) {
            f.sample(List.of(), List.of(at(0, f.target(2)), at(1, f.target(2).add(0, 0, 2))));
            var potion = new ThrownPotion(f.level, f.start.x, f.start.y, f.start.z);
            potion.setItem(PotionContents.createItemStack(Items.SPLASH_POTION, Potions.HARMING));
            f.launch(potion, 3).tick();
            h.assertTrue(f.data.hpOf(0) < f.data.hpOf(1) && f.data.hpOf(1) < 20, "Splash instant-damage falloff missing");
        }
        try (var f = new Fixture(h)) {
            f.sample(List.of(), List.of(at(0, f.target(2)), at(1, f.target(2).add(0, 0, 2))));
            var stack = new ItemStack(Items.FIREWORK_ROCKET);
            stack.set(DataComponents.FIREWORKS, new Fireworks(1, List.of(new FireworkExplosion(
                    FireworkExplosion.Shape.SMALL_BALL, it.unimi.dsi.fastutil.ints.IntList.of(0xffffff),
                    it.unimi.dsi.fastutil.ints.IntList.of(), false, false))));
            var rocket = new FireworkRocketEntity(f.level, stack, f.start.x, f.start.y, f.start.z, true);
            f.launch(rocket, 1.3).tick();
            h.assertTrue(f.data.hpOf(0) < f.data.hpOf(1) && f.data.hpOf(1) < 20, "Firework area falloff missing");
        }
        h.succeed();
    }

    @GameTest(template = TEMPLATE)
    public static void stormHexRegisteredActions(GameTestHelper h) throws Exception {
        if (ModList.get().isLoaded("hexcasting")) StormHexInteractionFixture.run(h);
        h.succeed();
    }
}
