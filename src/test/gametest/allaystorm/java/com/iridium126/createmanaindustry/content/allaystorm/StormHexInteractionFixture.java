package com.iridium126.createmanaindustry.content.allaystorm;

import at.petrak.hexcasting.api.casting.castables.ConstMediaAction;
import at.petrak.hexcasting.api.casting.ActionRegistryEntry;
import at.petrak.hexcasting.api.casting.castables.SpellAction;
import at.petrak.hexcasting.api.casting.eval.env.StaffCastEnv;
import at.petrak.hexcasting.api.casting.eval.vm.CastingImage;
import at.petrak.hexcasting.api.casting.eval.vm.CastingVM;
import at.petrak.hexcasting.api.casting.iota.*;
import at.petrak.hexcasting.api.casting.mishaps.MishapBadLocation;
import at.petrak.hexcasting.api.misc.MediaConstants;
import at.petrak.hexcasting.api.utils.TreeList;
import at.petrak.hexcasting.common.lib.hex.HexActions;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Sample;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import java.util.List;

final class StormHexInteractionFixture {
    static void run(GameTestHelper h) throws Exception {
        try (var f = new StormInteractionGameTests.Fixture(h)) {
            var own = f.target(3);
            var authority = own.add(0, 0, 5);
            f.sample(List.of(new Sample(0, authority, Vec3.ZERO)), List.of(new Sample(0, own, new Vec3(6, 0, 0))));
            long[] payments = {0};
            var env = new StaffCastEnv(f.caster, InteractionHand.MAIN_HAND) {
                @Override public boolean hasEditPermissionsAt(BlockPos pos) { return true; }
                @Override public long extractMediaEnvironment(long cost, boolean simulate) {
                    if (!simulate) payments[0] += cost;
                    return 0;
                }
            };
            var deny = new StaffCastEnv(f.caster, InteractionHand.MAIN_HAND) {
                @Override public boolean hasEditPermissionsAt(BlockPos pos) { return false; }
            };
            var item = (ConstMediaAction) HexActions.GET_ENTITY$ITEM.value().action();
            var ray = (ConstMediaAction) HexActions.RAYCAST_ENTITY.value().action();
            var zone = (ConstMediaAction) HexActions.ZONE_ENTITY.value().action();
            var feet = (ConstMediaAction) HexActions.ENTITY_POS$FOOT.value().action();
            var eyes = (ConstMediaAction) HexActions.ENTITY_POS$EYE.value().action();
            var speed = (ConstMediaAction) HexActions.ENTITY_VELOCITY.value().action();
            var add = (SpellAction) HexActions.ADD_MOTION.value().action();
            var teleport = (SpellAction) HexActions.TELEPORT.value().action();
            var sweep = (SpellAction) HexActions.BRAINSWEEP.value().action();
            var real = EntityType.ALLAY.create(f.level);
            real.setPos(own.add(0, 0, 1.5));
            f.level.addFreshEntity(real);
            try {
                Iota chosen = cast(env, HexActions.GET_ENTITY$LIVING.value(), new Vec3Iota(own)).getLast();
                h.assertTrue(chosen instanceof EntityIota, "Point selector missed caster's GPU sample");
                var member = (EntityIota) chosen;
                h.assertTrue(item.execute(List.of(new Vec3Iota(own)), env).getFirst() instanceof NullIota, "Allay passed item filter");
                var rayHit = (EntityIota) ray.execute(List.of(new Vec3Iota(f.start), new Vec3Iota(new Vec3(1, 0, 0))), env).getFirst();
                h.assertTrue(rayHit.getEntityId().equals(member.getEntityId()), "Ray picked the wrong source or member");
                var ordered = ((ListIota) zone.execute(List.of(new Vec3Iota(own), new DoubleIota(2)), env).getFirst()).getList();
                h.assertTrue(ordered.size() == 2 && ((EntityIota) ordered.get(0)).getEntityId().equals(member.getEntityId())
                        && ((EntityIota) ordered.get(1)).getEntityId().equals(real.getUUID()), "Range selector did not merge and sort");
                var ops = f.level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
                var encoded = IotaType.TYPED_CODEC.encodeStart(ops, member).getOrThrow();
                var decoded = (EntityIota) IotaType.TYPED_CODEC.parse(ops, encoded).getOrThrow();
                h.assertTrue(decoded.getEntityId().equals(member.getEntityId()), "Iota codec lost GPU identity");
                var nether = f.level.getServer().getLevel(Level.NETHER);
                if (nether != null) h.assertTrue(decoded.getEntity(nether) == null, "Iota resolved across dimensions");
                h.assertTrue(read(feet, decoded, env).equals(own) && read(eyes, decoded, env).y > own.y, "Foot and eye positions were not sampled");
                h.assertTrue(read(speed, decoded, env).distanceTo(new Vec3(.3, 0, 0)) < 1e-6, "Velocity not converted to blocks per tick");
                var impulse = add.execute(List.of(decoded, new Vec3Iota(new Vec3(2, 0, 0))), env);
                h.assertTrue(impulse.getCost() == 4 * MediaConstants.DUST_UNIT, "Add Motion computed a different media cost");
                long before = payments[0];
                cast(env, HexActions.ADD_MOTION.value(), decoded, new Vec3Iota(new Vec3(2, 0, 0)));
                h.assertTrue(payments[0] - before == impulse.getCost(), "Registered Add Motion did not consume its original cost");
                h.assertTrue(read(speed, decoded, env).distanceTo(new Vec3(1.6, 0, 0)) < 1e-6, "Immediate readback missed capped GPU motion");
                var delta = new Vec3(1, 1, 0);
                teleport.execute(List.of(decoded, new Vec3Iota(delta)), env).getEffect().cast(env);
                h.assertTrue(read(feet, decoded, env).equals(own.add(delta)), "Teleport immediate readback missed the original member");

                var pos = h.absolutePos(new BlockPos(5, 3, 4));
                f.level.setBlockAndUpdate(pos, Blocks.AMETHYST_BLOCK.defaultBlockState());
                var args = List.<Iota>of(decoded, new Vec3Iota(Vec3.atCenterOf(pos)));
                try {
                    sweep.execute(args, deny);
                    h.fail("Brainsweep accepted denied permissions");
                } catch (MishapBadLocation expected) {
                    h.assertTrue(!f.data.dead.get(0), "Denied spell consumed the member");
                }
                var spell = sweep.execute(args, env);
                spell.getEffect().cast(deny);
                h.assertTrue(f.level.getBlockState(pos).is(Blocks.AMETHYST_BLOCK) && !f.data.dead.get(0), "Cast phase skipped permissions");
                spell.getEffect().cast(env);
                var quenched = BuiltInRegistries.BLOCK.get(ResourceLocation.parse("hexcasting:quenched_allay"));
                h.assertTrue(f.level.getBlockState(pos).is(quenched) && f.data.dead.get(0), "Real quench recipe or member consumption failed");
                f.level.setBlockAndUpdate(pos, Blocks.AMETHYST_BLOCK.defaultBlockState());
                spell.getEffect().cast(env);
                h.assertTrue(decoded.getEntity(f.level) == null && f.level.getBlockState(pos).is(Blocks.AMETHYST_BLOCK), "Dead Iota allowed a repeat quench");
            } finally { real.discard(); }
        }
    }

    private static Vec3 read(ConstMediaAction action, EntityIota member, StaffCastEnv env) throws Exception {
        return ((Vec3Iota) action.execute(List.of(member), env).getFirst()).getVec3();
    }

    private static TreeList<Iota> cast(StaffCastEnv env, ActionRegistryEntry action, Iota... args) {
        var initial = new CastingImage(TreeList.from(List.of(args)), 0, TreeList.empty(), false, false, 0, java.util.Map.of());
        var vm = new CastingVM(initial, env);
        vm.queueExecuteAndWrapIotas(List.of(new PatternIota(action.prototype())), env.getWorld());
        return vm.getImage().getStack();
    }
}
