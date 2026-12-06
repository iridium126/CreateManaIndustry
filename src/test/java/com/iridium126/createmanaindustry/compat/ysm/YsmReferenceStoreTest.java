package com.iridium126.createmanaindustry.compat.ysm;

import static org.junit.jupiter.api.Assertions.*;
import static com.iridium126.createmanaindustry.compat.ysm.YsmTestFixtures.awaitPersist;
import static com.iridium126.createmanaindustry.compat.ysm.YsmTestFixtures.sampleArchive;

import com.iridium126.createmanaindustry.compat.ysm.model.YsmGeometry;
import com.iridium126.createmanaindustry.compat.ysm.model.YsmModelSnapshot;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class YsmReferenceStoreTest {
    @Test
    void persistsDeduplicatedImmutableNodesAndSourceAcrossRestart(@TempDir Path world, @TempDir Path otherWorld) throws Exception {
        YsmModelSnapshot snapshot = YsmModelSnapshot.fromArchive(sampleArchive());
        String oldRoot;
        String newRoot;
        String oldCube;
        String newCube;
        try (var store = new YsmReferenceStore(world)) {
            var saved = awaitPersist(store, snapshot);
            assertEquals(1, saved.roots().size());
            oldRoot = saved.roots().getFirst();

            var rootNode = store.readGroup(oldRoot);
            String boneKey = store.groupKeys(rootNode).getFirst();
            var boneNode = store.readGroup(boneKey);
            oldCube = store.cubeKeys(boneNode).getFirst();
            var cube = store.readCube(oldCube);
            assertEquals(oldCube, store.writeCubeReference(cube, oldCube), "identical geometry and source should share its preview handle");
            assertArrayEquals(new byte[]{1, 2, 3, 4}, store.preview(oldCube, true).texture(),
                    "cube references inherit the source texture context");

            var edited = new YsmGeometry.Cube(new YsmGeometry.Vector(7, 8, 9), cube.size(), cube.pivot(),
                    cube.rotation(), cube.scale(), cube.inflate(), cube.visible(), cube.faces(), cube.extraJson());
            newCube = store.writeCube(edited);
            String newBone = store.writeGroup(boneNode.value(), List.of(newCube), store.groupKeys(boneNode));
            newRoot = store.writeGroup(rootNode.value(), store.cubeKeys(rootNode), List.of(newBone));

            var oldModel = store.materializeGroups(List.of(oldRoot)).getFirst();
            var newModel = store.materializeGroups(List.of(newRoot)).getFirst();
            assertEquals(0, oldModel.children().getFirst().cubes().getFirst().origin().x());
            assertEquals(7, newModel.children().getFirst().cubes().getFirst().origin().x());
            var editedArchive = snapshot.apply(List.of(newModel));
            var rebuilt = YsmModelSnapshot.fromArchive(editedArchive);
            assertEquals(7, rebuilt.roots().getFirst().children().getFirst().cubes().getFirst().origin().x());
            assertArrayEquals(new byte[]{1, 2, 3, 4}, editedArchive.resource("textures/player.png"),
                    "editing geometry must preserve untouched resources");
            assertThrows(IllegalArgumentException.class, () -> snapshot.apply(List.of()));
        }

        try (var reopened = new YsmReferenceStore(world)) {
            var restoredSource = awaitLoad(reopened, snapshot.digest()).snapshot();
            assertEquals(snapshot.digest(), restoredSource.digest());
            assertEquals(snapshot.archive().digest(), restoredSource.archive().digest());
            assertEquals(0, reopened.materializeGroups(List.of(oldRoot)).getFirst()
                    .children().getFirst().cubes().getFirst().origin().x());
            assertArrayEquals(new byte[]{1, 2, 3, 4}, reopened.preview(oldCube, true).texture(),
                    "preview handles retain source context after reopening the world store");
            assertEquals(7, reopened.materializeGroups(List.of(newRoot)).getFirst()
                    .children().getFirst().cubes().getFirst().origin().x());
            assertNotEquals(oldCube, newCube);
            assertThrows(IllegalArgumentException.class, () -> reopened.readCube("f".repeat(64)));
            assertEquals(YsmReferenceStore.State.MISSING, reopened.querySnapshot("e".repeat(64)).state());
        }

        // The same object content gets another world-scoped key in a different save.
        try (var other = new YsmReferenceStore(otherWorld)) {
            var otherCube = other.writeCube(YsmModelSnapshot.fromArchive(sampleArchive())
                    .roots().getFirst().children().getFirst().cubes().getFirst());
            assertNotEquals(oldCube, otherCube, "references must not resolve accidentally in another world");
            assertThrows(IllegalArgumentException.class, () -> other.readCube(oldCube));
            assertThrows(IllegalArgumentException.class, () -> other.preview(oldCube, true));
        }

        Path object = world.resolve("data/createmanaindustry/model/objects")
                .resolve(newCube.substring(0, 2)).resolve(newCube + ".bin");
        byte[] corrupt = Files.readAllBytes(object);
        corrupt[corrupt.length - 1] ^= 0x01;
        Files.write(object, corrupt, StandardOpenOption.TRUNCATE_EXISTING);
        try (var reopened = new YsmReferenceStore(world)) {
            assertThrows(IllegalArgumentException.class, () -> reopened.readCube(newCube));
        }

        Path archive = world.resolve("data/createmanaindustry/model/archives")
                .resolve(snapshot.digest().substring(0, 2)).resolve(snapshot.digest() + ".bin");
        byte[] corruptArchive = Files.readAllBytes(archive);
        corruptArchive[corruptArchive.length - 1] ^= 0x01;
        Files.write(archive, corruptArchive, StandardOpenOption.TRUNCATE_EXISTING);
        try (var reopened = new YsmReferenceStore(world)) {
            var result = awaitLoad(reopened, snapshot.digest());
            assertEquals(YsmReferenceStore.State.FAILED, result.state());
            assertTrue(result.reason().contains("SHA-256 verification failed"));
        }
    }

    private static YsmReferenceStore.SnapshotResult awaitLoad(YsmReferenceStore store, String digest) throws Exception {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            var result = store.querySnapshot(digest);
            if (result.state() == YsmReferenceStore.State.READY || result.state() == YsmReferenceStore.State.FAILED
                    || result.state() == YsmReferenceStore.State.MISSING) return result;
            Thread.sleep(5);
        }
        fail("Timed out loading YSM reference snapshot");
        throw new AssertionError();
    }

}
