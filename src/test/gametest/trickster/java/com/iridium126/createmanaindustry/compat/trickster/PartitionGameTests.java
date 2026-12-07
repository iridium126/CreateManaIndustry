package com.iridium126.createmanaindustry.compat.trickster;

import com.iridium126.createmanaindustry.CMIComponents;
import com.iridium126.createmanaindustry.compat.trickster.anima.BatteryAnima;
import com.iridium126.createmanaindustry.compat.trickster.casting.*;
import com.iridium126.createmanaindustry.compat.trickster.partition.*;
import com.iridium126.createmanaindustry.compat.trickster.greattrick.*;
import at.petrak.hexcasting.api.casting.eval.env.StaffCastEnv;
import at.petrak.hexcasting.common.lib.HexDataComponents;
import com.mojang.authlib.GameProfile;
import dev.enjarai.trickster.spell.*;
import dev.enjarai.trickster.spell.execution.*;
import dev.enjarai.trickster.spell.execution.source.PlayerSpellSource;
import dev.enjarai.trickster.spell.fragment.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.*;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.*;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.gametest.*;
import org.joml.Vector3d;
import java.util.*;

@GameTestHolder("createmanaindustry")
@PrefixGameTestTemplate(false)
public final class PartitionGameTests {
    private static ServerPlayer player(GameTestHelper h){var sink=FakePlayerFactory.get(h.getLevel(),new GameProfile(UUID.randomUUID(),"PartitionTest"));var p=new ServerPlayer(h.getLevel().getServer(),h.getLevel(),sink.getGameProfile(),ClientInformation.createDefault());p.connection=sink.connection;p.setPos(h.absolutePos(BlockPos.ZERO).getCenter());p.getInventory().setItem(0,battery(1000000));return p;}
    @GameTest(template = "trickster_stock_test")
    public static void partitionFiltersMeleeAndExplosion(GameTestHelper helper) {
        var player = player(helper);
        var owner = new Object();
        var chain = CastChains.attach(new CastChain(), player, owner);
        try {
            var bounds = box(player, 0, 2);
            helper.assertTrue(PartitionManager.create(player, chain, bounds), "Could not create Partition");
            double x = bounds.minX(), y = bounds.minY() + .1, z = bounds.minZ() + 1.5;
            player.setPos(x - .6, y, z);
            var blocked = helper.spawn(EntityType.COW, new BlockPos(1, 1, 1));
            blocked.setNoAi(true);
            blocked.setPos(x + .6, y, z);
            var near = helper.spawn(EntityType.COW, new BlockPos(1, 1, 1));
            near.setNoAi(true);
            near.setPos(x - 1.5, y, z);
            var zombie = helper.spawn(EntityType.ZOMBIE, new BlockPos(1, 1, 1));
            zombie.setNoAi(true);
            zombie.setPos(x - .7, y, z);
            float health = blocked.getHealth();
            player.attack(blocked);
            helper.assertTrue(!zombie.doHurtTarget(blocked) && blocked.getHealth() == health,
                    "Melee hit an entity across the boundary");
            helper.assertTrue(zombie.doHurtTarget(near) && near.getHealth() < near.getMaxHealth(),
                    "Same-side melee was blocked");
            near.invulnerableTime = 0;
            float nearHealth = near.getHealth();
            Vec3 velocity = blocked.getDeltaMovement();
            var glass = BlockPos.containing(x + .5, y, z + 1);
            helper.getLevel().setBlockAndUpdate(glass, net.minecraft.world.level.block.Blocks.GLASS.defaultBlockState());
            helper.getLevel().explode(null, x - .4, y + .6, z, 2, net.minecraft.world.level.Level.ExplosionInteraction.TNT);
            helper.assertTrue(blocked.getHealth() == health && blocked.getDeltaMovement().equals(velocity),
                    "Explosion damaged or pushed the shielded entity");
            helper.assertTrue(near.getHealth() < nearHealth, "Explosion missed the same-side entity");
            helper.assertTrue(helper.getLevel().isEmptyBlock(glass), "Partition intercepted terrain damage");
            helper.succeed();
        } finally {
            CastChains.release(chain, owner);
        }
    }

    @GameTest(template = "trickster_stock_test")
    public static void partitionOrdersProjectileHitsAndReleasesAnchors(GameTestHelper helper) {
        var player = player(helper);
        var owner = new Object();
        var chain = CastChains.attach(new CastChain(), player, owner);
        try {
            var bounds = box(player, 0, 2);
            helper.assertTrue(PartitionManager.create(player, chain, bounds), "Could not create Partition");
            double x = bounds.minX(), y = bounds.minY() + 1.25, z = bounds.minZ() + 1.5;
            // GameTest places structure markers around the template in the incident corridor.
            for (int step = -3; step <= 2; step++)
                helper.getLevel().setBlockAndUpdate(BlockPos.containing(x + step, y, z),
                        net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
            var target = helper.spawn(EntityType.COW, new BlockPos(1, 1, 1));
            target.setNoAi(true);
            target.setPos(x + 1, y - .6, z);
            float health = target.getHealth();
            var arrow = EntityType.ARROW.create(helper.getLevel());
            arrow.setPos(x - 1, y, z);
            arrow.setDeltaMovement(4, 0, 0);
            arrow.tick();
            helper.assertTrue(embedded(arrow) && arrow.saveWithoutId(new net.minecraft.nbt.CompoundTag()).hasUUID("cmiPartitionAnchor")
                    && target.getHealth() == health && arrow.getX() < x
                    && arrow.getBoundingBox().maxX < x + 1e-5, "Arrow did not embed at the nearer virtual block");
            double anchored = arrow.getX();
            arrow.tick();
            helper.assertTrue(embedded(arrow) && arrow.getX() == anchored, "Arrow fell out of a live surface");

            var trident = new net.minecraft.world.entity.projectile.ThrownTrident(helper.getLevel(),
                    x - 1, y, z, new ItemStack(net.minecraft.world.item.Items.TRIDENT));
            trident.setDeltaMovement(4, 0, 0);
            trident.tick();
            helper.assertTrue(embedded(trident) && trident.getX() < x, "Trident did not embed at the boundary");

            var ball = EntityType.SNOWBALL.create(helper.getLevel());
            ball.setPos(x - 1, y, z);
            ball.setDeltaMovement(4, 0, 0);
            var ballHit = net.minecraft.world.entity.projectile.ProjectileUtil.getHitResultOnMoveVector(ball, entity -> true);
            helper.assertTrue(ballHit instanceof PartitionProjectileHit, "Snowball trace returned " + ballHit.getType()
                    + " at " + ballHit.getLocation() + ", barrier x=" + x + ", motion=" + ball.getDeltaMovement());
            ball.tick();
            helper.assertTrue(ball.isRemoved() && ball.getX() < x, "Snowball missed the incident side, removed="
                    + ball.isRemoved() + ", x=" + ball.getX() + ", wall=" + x + ", velocity=" + ball.getDeltaMovement());

            var near = helper.spawn(EntityType.COW, new BlockPos(1, 1, 1));
            near.setNoAi(true);
            near.setPos(x - 1.5, y - .6, z);
            var piercing = EntityType.ARROW.create(helper.getLevel());
            piercing.setPos(x - 3, y, z);
            piercing.setDeltaMovement(6, 0, 0);
            piercing.setBaseDamage(1);
            var piercingData = piercing.saveWithoutId(new net.minecraft.nbt.CompoundTag());
            piercingData.putByte("PierceLevel", (byte)1);
            piercing.readAdditionalSaveData(piercingData);
            piercing.tick();
            helper.assertTrue(near.getHealth() < near.getMaxHealth() && target.getHealth() == health && embedded(piercing),
                    "A piercing arrow must hit a near-side entity before embedding on the screen");

            near.discard();
            piercing.pickup = net.minecraft.world.entity.projectile.AbstractArrow.Pickup.ALLOWED;
            piercing.shakeTime = 0;
            piercing.playerTouch(player);
            helper.assertTrue(piercing.isRemoved(), "An embedded arrow could not be picked up");

            var enchantments = helper.getLevel().registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT);
            var loyalty = enchantments.getHolderOrThrow(net.minecraft.world.item.enchantment.Enchantments.LOYALTY);
            var enchanted = new ItemStack(net.minecraft.world.item.Items.TRIDENT);
            enchanted.enchant(loyalty, 1);
            player.setPos(x - 2, y, z);
            var returning = new net.minecraft.world.entity.projectile.ThrownTrident(helper.getLevel(), player, enchanted);
            returning.setPos(x - 1, y, z);
            returning.setDeltaMovement(4, 0, 0);
            returning.tick();
            helper.assertTrue(embedded(returning), "Loyalty trident skipped the virtual block");
            for (int tick = 0; tick < 7; tick++) returning.tick();
            helper.assertTrue(returning.isNoPhysics() && !embedded(returning), "A loyal trident did not start returning");

            var ahead = BlockPos.containing(x - 2, y, z);
            helper.getLevel().setBlockAndUpdate(ahead, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
            var second = EntityType.ARROW.create(helper.getLevel());
            second.setPos(x - 3, y, z);
            second.setDeltaMovement(5, 0, 0);
            second.tick();
            helper.assertTrue(embedded(second) && second.getX() < x - 1, "A nearer real block lost priority");

            PartitionManager.end(chain);
            arrow.tick();
            trident.tick();
            helper.assertTrue(!embedded(arrow) && !embedded(trident), "Arrows stayed embedded after barrier removal");
            helper.assertTrue(PartitionManager.firstHit(helper.getLevel(), new Vec3(x - 1, y, z), new Vec3(x + 1, y, z)) == null,
                    "Removed face still intercepts attacks");
            helper.succeed();
        } finally {
            CastChains.release(chain, owner);
        }
    }

    @GameTest(template = "trickster_stock_test")
    public static void partitionStopsWardenSonicBoom(GameTestHelper helper) {
        var player = player(helper);
        var owner = new Object();
        var chain = CastChains.attach(new CastChain(), player, owner);
        try {
            var bounds = box(player, 0, 2);
            helper.assertTrue(PartitionManager.create(player, chain, bounds), "Could not create Partition");
            double x = bounds.minX(), y = bounds.minY() + .1, z = bounds.minZ() + 1.5;
            var warden = EntityType.WARDEN.create(helper.getLevel());
            warden.setPos(x - 1.5, y, z);
            var cow = helper.spawn(EntityType.COW, new BlockPos(1, 1, 1));
            cow.setNoAi(true);
            cow.setPos(x + 1, y, z);
            var brain = warden.getBrain();
            brain.setMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.ATTACK_TARGET, cow);
            var behavior = new net.minecraft.world.entity.ai.behavior.warden.SonicBoom();
            long tick = helper.getLevel().getGameTime();
            helper.assertTrue(behavior.tryStart(helper.getLevel(), warden, tick), "Warden failed to charge");
            brain.eraseMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.SONIC_BOOM_SOUND_DELAY);
            float health = cow.getHealth();
            Vec3 movement = cow.getDeltaMovement();
            behavior.tickOrStop(helper.getLevel(), warden, tick + 1);
            helper.assertTrue(cow.getHealth() == health && cow.getDeltaMovement().equals(movement),
                    "Sonic boom damaged or pushed a protected entity");

            cow.setPos(x - 3, y, z);
            brain.eraseMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.SONIC_BOOM_SOUND_COOLDOWN);
            behavior.tickOrStop(helper.getLevel(), warden, tick + 2);
            helper.assertTrue(cow.getHealth() < health, "Sonic boom failed on the same side");
            helper.succeed();
        } finally {
            CastChains.release(chain, owner);
        }
    }

    private static boolean embedded(net.minecraft.world.entity.projectile.AbstractArrow projectile) {
        return projectile.saveWithoutId(new net.minecraft.nbt.CompoundTag()).getBoolean("inGround");
    }

    private static ItemStack battery(long balance){var b=new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse("hexcasting:battery")));b.set(HexDataComponents.MEDIA_MAX,640000000L);b.set(CMIComponents.ANIMA.get(),balance);return b;}
    private static PartitionBounds box(ServerPlayer p,int low,int high){var b=p.blockPosition();return new PartitionBounds(b.getX()+low,b.getY()+low,b.getZ()+low,b.getX()+high,b.getY()+high,b.getZ()+high);}
    private static SpellContext ctx(ServerPlayer p){return new SpellContext(new ExecutionState(List.of()),new PlayerSpellSource(p),new TickData());}
    private static VectorFragment vector(Vec3 p){return new VectorFragment(new Vector3d(p.x,p.y,p.z));}
    @GameTest(template="trickster_stock_test")
    public static void volumePaymentReplacementAndFailureAreAtomic(GameTestHelper h){var p=player(h);Object owner=new Object();var c=CastChains.attach(new CastChain(),p,owner);try(var scope=CastChains.enter(c)) {
        var b=box(p,0,1);long before=BatteryAnima.available(p);
        h.assertTrue(PartitionManager.create(p,c,b),"Create failed");h.assertTrue(BatteryAnima.available(p)==before-8000,"Wrong volume cost");var old=c.partition();
        p.getInventory().setItem(0,battery(0));h.assertTrue(!PartitionManager.create(p,c,box(p,0,2))&&old.equals(c.partition()),"Insufficient balance replaced old domain");
        p.getInventory().setItem(0,battery(30000));h.assertTrue(PartitionManager.create(p,c,box(p,0,2)),"Same-chain intersecting replacement failed");h.assertTrue(BatteryAnima.available(p)==3000,"Replacement did not charge full new volume");
        h.assertTrue(!PartitionManager.create(p,c,box(p,50,51)),"Out of range creation succeeded");h.succeed();
    }finally{CastChains.release(c,owner);}}
    @GameTest(template="trickster_stock_test")
    public static void multiBatteryPaymentAndBooleanIdentity(GameTestHelper h){var p=player(h);p.getInventory().setItem(0,battery(400));p.getInventory().setItem(1,battery(600));Object owner=new Object();var c=CastChains.attach(new CastChain(),p,owner);try(var scope=CastChains.enter(c)) {
        var args=List.<Fragment>of(vector(p.position()),vector(p.position()));
        h.assertTrue(GreatTricks.PARTITION.activate(ctx(p),args)==BooleanFragment.TRUE,"Success did not return true");h.assertTrue(BatteryAnima.available(p)==0,"Multi-battery debit failed");
        h.assertTrue(GreatTricks.PARTITION.activate(ctx(p),args)==BooleanFragment.FALSE,"Insufficient balance did not return false");
        h.assertTrue(GreatTricks.PARTITION.activate(ctx(p),List.of(new NumberFragment(0)))==BooleanFragment.FALSE,"Invalid arguments did not return false");h.succeed();
    }finally{CastChains.release(c,owner);}}
    @GameTest(template="trickster_stock_test")
    public static void globalRangeInversionAndSameOutsideMembership(GameTestHelper h){var p=player(h);Object owner=new Object();var c=CastChains.attach(new CastChain(),p,owner);try {
        h.assertTrue(PartitionManager.create(p,c,box(p,0,2)),"Create failed");var env=new StaffCastEnv(p,InteractionHand.MAIN_HAND);Vec3 outside=p.position().add(4,0,0);
        h.assertTrue(!env.isVecInRange(outside),"Independent casting crossed domain");
        try(var scope=CastChains.enter(c)){c.toggle();h.assertTrue(env.isVecInRange(outside),"Inversion did not complement infinite reach");c.toggle();}
        var from=p.position().add(-2,0,0);h.assertTrue(!PartitionManager.crosses(p.level(),from,outside),"Outside-to-outside counted as crossing");
        CastChains.release(c,owner);h.assertTrue(env.isVecInRange(outside),"Chain end retained domain");h.succeed();
    }finally{CastChains.release(c,owner);}}
    @GameTest(template="trickster_stock_test")
    public static void nestedDomainsAndContactConflict(GameTestHelper h){var p=player(h);Object a=new Object(),b=new Object();var c=CastChains.attach(new CastChain(),p,a);var d=CastChains.attach(new CastChain(),p,b);try {
        h.assertTrue(PartitionManager.create(p,c,box(p,-3,3)),"Outer failed");h.assertTrue(PartitionManager.create(p,d,box(p,-1,1)),"Strict nesting failed");
        var saved=d.partition();long balance=BatteryAnima.available(p);h.assertTrue(!PartitionManager.create(p,d,box(p,-3,0)),"Touching boundaries accepted");
        h.assertTrue(d.partition().equals(saved)&&BatteryAnima.available(p)==balance,"Failed conflict mutated state");h.succeed();
    }finally{CastChains.release(c,a);CastChains.release(d,b);}}
    @GameTest(template="trickster_stock_test")
    public static void sweptMovementAndStandardTeleportsCannotCross(GameTestHelper h){var p=player(h);Object owner=new Object();var c=CastChains.attach(new CastChain(),p,owner);try {
        var b=box(p,0,2);h.assertTrue(PartitionManager.create(p,c,b),"Create failed");var cow=h.spawn(EntityType.COW,new BlockPos(1,1,1));
        cow.setPos(b.minX()+1.5,b.minY()+1,b.minZ()+1.5);var start=cow.position();cow.move(MoverType.SELF,new Vec3(10000,0,0));
        h.assertTrue(cow.getBoundingBox().maxX<=b.high(0)+1e-6,"High speed escaped");
        cow.teleportTo(b.high(0)+2,cow.getY(),cow.getZ());h.assertTrue(cow.getX()<b.high(0),"Entity teleport escaped");
        h.assertTrue(!PartitionCollision.teleportAllowed(p,new Vec3(b.high(0)+2,p.getY(),p.getZ())),"Player teleport allowed");
        cow.noPhysics=true;cow.move(MoverType.SELF,new Vec3(10,0,0));h.assertTrue(cow.getX()>b.high(0),"noPhysics not exempt");h.succeed();
    }finally{CastChains.release(c,owner);}}
    @GameTest(template="trickster_stock_test")
    public static void cutEntitiesEscapeOnceThenCollide(GameTestHelper h){var p=player(h);var b=box(p,0,2);var cow=h.spawn(EntityType.COW,new BlockPos(1,1,1));cow.setPos(b.minX(),b.minY()+.2,b.minZ()+1.5);Object owner=new Object();var c=CastChains.attach(new CastChain(),p,owner);try {
        h.assertTrue(PartitionManager.create(p,c,b),"Cut creation rejected");h.assertTrue(PartitionCollision.clip(cow,new Vec3(-2,0,0),cow.getBoundingBox()).x==-2,"Cut entity cannot escape");
        cow.move(MoverType.SELF,new Vec3(-2,0,0));h.assertTrue(PartitionCollision.clip(cow,new Vec3(100,0,0),cow.getBoundingBox()).x<2,"Escape exemption renewed");h.succeed();
    }finally{CastChains.release(c,owner);}}
    @GameTest(template="trickster_stock_test")
    public static void distanceFeesFailBeforeNativeItemAccessAndIgnoreInversion(GameTestHelper h){var p=player(h);Object owner=new Object();var c=CastChains.attach(new CastChain(),p,owner);try(var scope=CastChains.enter(c)) {
        h.assertTrue(PartitionManager.create(p,c,box(p,0,1)),"Create failed");c.toggle();var context=ctx(p);long balance=BatteryAnima.available(p);boolean failed=false;
        try{dev.enjarai.trickster.spell.trick.Tricks.SUMMON_ARROW.activate(context,List.of(vector(p.position().add(4,0,0))));}catch(dev.enjarai.trickster.spell.exception.blunder.WrappedBlunder e){failed=e.blunder instanceof PartitionFees.InfiniteDistanceBlunder;}
        h.assertTrue(failed,"Arrow did not report infinite cost before missing-item check");h.assertTrue(BatteryAnima.available(p)==balance,"Infinite fee debited Anima");h.succeed();
    }finally{CastChains.release(c,owner);}}

    @GameTest(template="trickster_stock_test")
    public static void sentinelTrueNamesAndPlayerlessEnvironments(GameTestHelper h) throws Exception {
        var p=player(h);var other=player(h);Object owner=new Object();var c=CastChains.attach(new CastChain(),p,owner);
        var field=at.petrak.hexcasting.api.mod.HexConfig.server().getClass().getDeclaredField("doesTrueNameHaveAmbit");field.setAccessible(true);
        var config=(net.neoforged.neoforge.common.ModConfigSpec.BooleanValue)field.get(null);boolean previous=config.get();
        try {
            h.assertTrue(PartitionManager.create(p,c,box(p,0,1)),"Create failed");var env=new StaffCastEnv(p,InteractionHand.MAIN_HAND);var outside=p.position().add(4,0,0);other.setPos(outside);
            at.petrak.hexcasting.xplat.IXplatAbstractions.INSTANCE.setSentinel(p,new at.petrak.hexcasting.api.player.Sentinel(true,outside,h.getLevel().dimension()));
            h.assertTrue(!env.isVecInRange(outside),"Finite sentinel crossed partition");
            config.set(true);h.assertTrue(env.isEntityInRange(other),"True-name exemption was overridden");config.set(false);h.assertTrue(!env.isEntityInRange(other),"True name ignored disabled exemption");
            h.setBlock(BlockPos.ZERO,dev.enjarai.trickster.block.ModBlocks.SPELL_CONSTRUCT);
            var construct=new com.iridium126.createmanaindustry.compat.trickster.construct.ConstructCastEnv(h.getLevel(),h.getBlockEntity(BlockPos.ZERO));
            h.assertTrue(construct.getCastingEntity()==null&&!construct.isVecInRange(outside),"Playerless environment crossed boundary");h.succeed();
        }finally{config.set(previous);at.petrak.hexcasting.xplat.IXplatAbstractions.INSTANCE.setSentinel(p,null);CastChains.release(c,owner);}
    }
    @GameTest(template="trickster_stock_test")
    public static void creationImmediatelyRefreshesSharedFate(GameTestHelper h) {
        var p = player(h);
        Object owner = new Object();
        var c = CastChains.attach(new CastChain(), p, owner);
        var target = h.spawn(EntityType.COW, new BlockPos(1, 1, 1));
        target.setPos(p.position().add(4, 0, 0));
        // Random template placement can put the four-block endpoint in a
        // neighbouring chunk. Native EntityFragment requires entity ticking.
        var chunk = target.chunkPosition();
        boolean alreadyForced = h.getLevel().getForcedChunks().contains(chunk.toLong());
        h.getLevel().setChunkForced(chunk.x, chunk.z, true);
        h.startSequence().thenWaitUntil(() -> h.assertTrue(
                dev.enjarai.trickster.spell.fragment.EntityFragment.isValidEntity(target),
                "Shared Fate fixture is waiting for its target's entity-ticking chunk"))
                .thenExecute(() -> {
                    try {
                        com.iridium126.createmanaindustry.compat.trickster.sharedfate.SharedFateManager.bind(p, target, c, 32000);
                        h.assertTrue(c.fateTargets().size() == 1, "Initial binding failed");
                        h.assertTrue(PartitionManager.create(p, c, box(p, 0, 1)), "Create failed");
                        h.assertTrue(c.fateTargets().isEmpty(), "Cross-partition fate retained until next tick");
                    } finally {
                        CastChains.release(c, owner);
                        h.getLevel().setChunkForced(chunk.x, chunk.z, alreadyForced);
                    }
                }).thenSucceed();
    }
    @GameTest(template="trickster_stock_test")
    public static void savedExecutorRetainsAllEffectsAndConflictDropsOnlyPartition(GameTestHelper h){
        var p=player(h);Object owner=new Object(),otherOwner=new Object();var c=CastChains.attach(new CastChain(),p,owner);var d=CastChains.attach(new CastChain(),p,otherOwner);
        try {
            h.assertTrue(PartitionManager.create(p,c,box(p,0,1)),"Create failed");var saved=c.partition();c.toggle();var target=UUID.randomUUID();c.addFateTarget(target);
            var executor=new dev.enjarai.trickster.spell.execution.executor.DefaultSpellExecutor(new SpellPart(new NumberFragment(1)),List.of());
            ((ExecutorChainAccess)(Object)executor).cmi$executorChain(c);
            h.assertTrue(executor.type()==GreatTricks.PARTITION_EXECUTOR,"Wrong saved executor type");
            var serializer=io.wispforest.endec.format.edm.EdmSerializer.of();
            SpellExecutor.INTERNAL_ENDEC.encode(io.wispforest.endec.SerializationContext.empty(),serializer,executor);
            var restored=SpellExecutor.INTERNAL_ENDEC.decode(io.wispforest.endec.SerializationContext.empty(),io.wispforest.endec.format.edm.EdmDeserializer.of(serializer.result()));
            var copy=((ExecutorChainAccess)(Object)restored).cmi$executorChain();
            h.assertTrue(copy.id().equals(c.id())&&copy.inverted()&&copy.fateTargets().equals(List.of(target))&&copy.partition().equals(saved),"Executor lost saved effects");
            PartitionManager.suspend(c);h.assertTrue(c.partition().equals(saved)&&!PartitionManager.active(p.level()),"Suspension lost saved domain or retained runtime");
            long balance=BatteryAnima.available(p);PartitionManager.resume(c,p);h.assertTrue(PartitionManager.active(p.level())&&BatteryAnima.available(p)==balance,"Resume charged again");
            PartitionManager.suspend(c);h.assertTrue(PartitionManager.create(p,d,box(p,0,1)),"Conflict fixture failed");PartitionManager.resume(c,p);
            h.assertTrue(c.partition()==null&&c.inverted()&&c.fateTargets().equals(List.of(target)),"Conflict damaged other effects");h.succeed();
        }finally{CastChains.release(c,owner);CastChains.release(d,otherOwner);}
    }
    @GameTest(template="trickster_stock_test")
    public static void vehiclesPassengersProjectilesAndExemptIds(GameTestHelper h){
        var p=player(h);Object owner=new Object();var c=CastChains.attach(new CastChain(),p,owner);var previous=com.iridium126.createmanaindustry.infrastructure.config.ServerConfig.partitionMovementExemptEntities;
        try {
            var b=box(p,0,3);h.assertTrue(PartitionManager.create(p,c,b),"Create failed");
            var boat=h.spawn(EntityType.BOAT,new BlockPos(1,1,1));boat.setPos(b.minX()+2,b.minY()+1,b.minZ()+2);
            var passenger=h.spawn(EntityType.COW,new BlockPos(1,1,1));passenger.setPos(boat.position());passenger.startRiding(boat,true);
            h.assertTrue(PartitionCollision.clip(boat,new Vec3(100,0,0),boat.getBoundingBox()).x<2,"Vehicle group escaped");
            com.iridium126.createmanaindustry.infrastructure.config.ServerConfig.partitionMovementExemptEntities=List.of("minecraft:boat");
            h.assertTrue(PartitionCollision.exempt(boat)&&PartitionCollision.exempt(passenger),"Exempt vehicle did not carry passenger exemption");passenger.stopRiding();h.assertTrue(!PartitionCollision.exempt(passenger),"Dismount retained exemption");
            var arrow=h.spawn(EntityType.ARROW,new BlockPos(1,1,1));arrow.setPos(b.minX()+2,b.minY()+1,b.minZ()+2);arrow.tickCount=2;arrow.setPos(b.high(0)+100,arrow.getY(),arrow.getZ());
            h.assertTrue(arrow.getBoundingBox().maxX<=b.high(0)+1e-6,"Direct projectile integration crossed barrier");
            arrow.tickCount=0;arrow.setPos(b.minX()-2,b.minY()+1,b.minZ()+2);arrow.tickCount=2;
            arrow.teleportTo(b.high(0)+100,arrow.getY(),arrow.getZ());h.assertTrue(arrow.getX()>b.high(0),"Outside-to-outside projectile teleport was treated as travel");
            var outside=h.spawn(EntityType.COW,new BlockPos(1,1,1));outside.setPos(b.minX()-2,b.minY()+1,b.minZ()-2);
            var diagonal=new Vec3(100,0,100);h.assertTrue(PartitionCollision.clip(outside,diagonal,outside.getBoundingBox()).subtract(diagonal).lengthSqr()>1,"Diagonal sweep tunneled through opposite corners");h.succeed();
        }finally{com.iridium126.createmanaindustry.infrastructure.config.ServerConfig.partitionMovementExemptEntities=previous;CastChains.release(c,owner);}
    }
}
