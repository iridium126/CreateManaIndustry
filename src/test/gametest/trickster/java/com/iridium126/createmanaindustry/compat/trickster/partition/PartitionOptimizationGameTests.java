package com.iridium126.createmanaindustry.compat.trickster.partition;

import com.iridium126.createmanaindustry.compat.trickster.casting.CastChain;
import com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionPacket;
import com.mojang.authlib.GameProfile;
import java.util.*;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("createmanaindustry")
@PrefixGameTestTemplate(false)
public final class PartitionOptimizationGameTests {
    @GameTest(template = "trickster_stock_test")
    public static void partitionSynchronizationSendsOnlyChangedFields(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        var otherLevel = server.getLevel(Level.NETHER);
        helper.assertTrue(otherLevel != null && level != otherLevel, "Missing destination level");
        var player = new ServerPlayer(server, level, new GameProfile(UUID.randomUUID(), "PartitionObserver"),
                ClientInformation.createDefault());
        var recipient = new CapturedConnection(player);
        var first = barrier(new PartitionBounds(1000, 0, 1000, 1001, 1, 1001));
        var second = barrier(new PartitionBounds(2000, 0, 2000, 2001, 1, 2001));
        var distant = barrier(new PartitionBounds(3000, 0, 3000, 3001, 1, 3001));
        try {
            PartitionCollision.put(level, first);
            PartitionSynchronizer.created(level, first);
            PartitionSynchronizer.flush(server);

            level.players().add(player);
            PartitionSynchronizer.refresh(player);
            var initial = recipient.take(first);
            helper.assertTrue(initial.size() == 1 && !initial.getFirst().remove(), "Join missed a distant active field");
            PartitionSynchronizer.flush(server);
            helper.assertTrue(recipient.take(first).isEmpty(), "A stable field was resent");

            PartitionCollision.put(level, second);
            PartitionSynchronizer.created(level, second);
            var escapingId = UUID.randomUUID();
            for (int i = 0; i < 1024; i++) first.addEscaping(UUID.randomUUID());
            first.addEscaping(escapingId);
            helper.assertTrue(first.takeEscapingChange() && !first.takeEscapingChange(), "Escape change was not consumed once");
            PartitionSynchronizer.escapingChanged(level, first);
            first.addEscaping(escapingId);
            helper.assertTrue(!first.takeEscapingChange(), "Duplicate escape entry dirtied a field");

            PartitionSynchronizer.flush(server);
            var update = recipient.take(first);
            var created = recipient.take(second);
            helper.assertTrue(update.size() == 2 && update.getFirst().escaping().size() == 1024
                    && !update.getFirst().append() && update.getLast().append()
                    && update.getLast().escaping().size() == 1 && created.size() == 1 && created.getFirst().animate(),
                    "Wrong batched update or creation");
            PartitionSynchronizer.flush(server);
            helper.assertTrue(recipient.take(first).isEmpty() && recipient.take(second).isEmpty(), "Flushed field resent");

            PartitionCollision.put(otherLevel, distant);
            PartitionSynchronizer.created(otherLevel, distant);
            PartitionSynchronizer.flush(server);
            helper.assertTrue(recipient.take(distant).isEmpty(), "Other dimension leaked into the observer's snapshot");
            level.players().remove(player);
            player.setServerLevel(otherLevel);
            otherLevel.players().add(player);
            PartitionSynchronizer.refresh(player);
            var oldFirst = recipient.take(first);
            var oldSecond = recipient.take(second);
            var destination = recipient.take(distant);
            helper.assertTrue(oldFirst.size() == 1 && oldFirst.getFirst().remove()
                    && oldSecond.size() == 1 && oldSecond.getFirst().remove()
                    && destination.size() == 1 && !destination.getFirst().remove(), "Dimension switch left stale fields or missed the new snapshot");

            PartitionCollision.remove(otherLevel, distant.id);
            PartitionSynchronizer.removed(otherLevel, distant);
            PartitionSynchronizer.flush(server);
            var removed = recipient.take(distant);
            helper.assertTrue(removed.size() == 1 && removed.getFirst().remove(), "Active observer missed field removal");
            helper.succeed();
        } finally {
            level.players().remove(player);
            otherLevel.players().remove(player);
            PartitionCollision.remove(level, first.id);
            PartitionCollision.remove(level, second.id);
            PartitionCollision.remove(otherLevel, distant.id);
            PartitionSynchronizer.removed(level, first);
            PartitionSynchronizer.removed(level, second);
            PartitionSynchronizer.removed(otherLevel, distant);
            PartitionSynchronizer.flush(server);
        }
    }

    @GameTest(template = "trickster_stock_test")
    public static void partitionHierarchyPreservesFiniteAndNestedQueries(GameTestHelper helper) {
        var level = helper.getLevel();
        var index = new PartitionIndex();
        var outer = domain(level, new PartitionBounds(0, 0, 0, 10, 10, 10));
        var inner = domain(level, new PartitionBounds(3, 3, 3, 7, 7, 7));
        for (int i = 0; i < 64; i++) {
            int x = -10000 - i * 8;
            index.add(domain(level, new PartitionBounds(x, 0, 0, x + 3, 4, 4)));
            index.add(domain(level, new PartitionBounds(i, 100, 100, i + 1, 101, 101)));
        }
        index.add(inner);
        index.add(outer);
        var from = new Vec3(-2, 5, 5);
        var to = new Vec3(13, 5, 5);
        var hit = index.firstHit(level, from, to, null, null);
        var reverse = index.firstHit(level, to, from, null, null);
        helper.assertTrue(hit.field().equals(outer.id()) && hit.point().x == 0
                && reverse.field().equals(outer.id()) && reverse.point().x == 11, "Wrong first face across nested fields");
        AABB moving = new AABB(-2.5, 4, 4, -1.5, 6, 6);
        helper.assertTrue(index.firstHit(level, from, to, moving, null).fraction() < hit.fraction(),
                "Swept extent was ignored by the hierarchy");
        helper.assertTrue(index.firstHit(level, new Vec3(-2, 0, 5), new Vec3(13, 0, 5), null, null) == null,
                "Motion along the face was blocked");
        helper.assertTrue(!index.crosses(level, from, to, null)
                && index.crosses(level, from, new Vec3(1, 5, 5), null)
                && !index.crosses(level, from, new Vec3(1, 5, 5), outer.chain().id()),
                "Casting membership changed with the combat index");
        helper.assertTrue(index.conflict(level, new PartitionBounds(11, 3, 3, 12, 4, 4), null),
                "Shared face was lost from conflict candidates");
        index.remove(outer);
        helper.assertTrue(index.firstHit(level, from, to, null, null).field().equals(inner.id()), "Removal left a stale node");
        index.add(outer);
        helper.assertTrue(index.firstHit(level, from, to, null, null).field().equals(outer.id()), "Rebuild missed an added field");
        helper.succeed();
    }

    private static PartitionCollision.Barrier barrier(PartitionBounds bounds) {
        return new PartitionCollision.Barrier(UUID.randomUUID(), bounds, List.of());
    }

    private static PartitionManager.Domain domain(ServerLevel level, PartitionBounds bounds) {
        var barrier = barrier(bounds);
        return new PartitionManager.Domain(barrier.id, new CastChain(), level, barrier);
    }

    private static final class CapturedConnection extends ServerGamePacketListenerImpl {
        private final List<ClientboundPartitionPacket> received = new ArrayList<>();

        CapturedConnection(ServerPlayer player) {
            super(player.getServer(), new Connection(PacketFlow.SERVERBOUND), player,
                    CommonListenerCookie.createInitial(player.getGameProfile(), false));
        }

        @Override public boolean hasChannel(ResourceLocation id) {
            return ClientboundPartitionPacket.TYPE.id().equals(id);
        }

        @Override public void send(Packet<?> packet) {
            if (packet instanceof ClientboundCustomPayloadPacket payload
                    && payload.payload() instanceof ClientboundPartitionPacket partition) received.add(partition);
        }

        List<ClientboundPartitionPacket> take(PartitionCollision.Barrier barrier) {
            var result = received.stream().filter(packet -> packet.id().equals(barrier.id)).toList();
            received.removeIf(packet -> packet.id().equals(barrier.id));
            return result;
        }
    }
}
