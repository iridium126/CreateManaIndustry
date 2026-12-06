package com.iridium126.createmanaindustry.compat.ysm;

import static org.junit.jupiter.api.Assertions.fail;

import com.iridium126.createmanaindustry.compat.ysm.model.YsmModelSnapshot;
import com.iridium126.createmanaindustry.compat.ysm.model.YsmResourceArchive;
import java.nio.charset.StandardCharsets;
import java.util.Map;

public final class YsmTestFixtures {
    private YsmTestFixtures() {}

    public static YsmResourceArchive sampleArchive() {
        String manifest = "{\"files\":{\"player\":{\"model\":\"geometry/player.json\",\"texture\":\"textures/player.png\"}}}";
        String geometry = "{\"format_version\":\"1.12.0\",\"minecraft:geometry\":[{\"description\":{\"identifier\":\"geometry.test\",\"texture_width\":64,\"texture_height\":64},\"bones\":[{\"name\":\"root\",\"pivot\":[0,0,0],\"cubes\":[{\"origin\":[0,0,0],\"size\":[1,1,1],\"uv\":{\"north\":{\"uv\":[0,0],\"uv_size\":[1,1]}}}]}]}]}";
        return new YsmResourceArchive(Map.of(
                "ysm.json", manifest.getBytes(StandardCharsets.UTF_8),
                "geometry/player.json", geometry.getBytes(StandardCharsets.UTF_8),
                "textures/player.png", new byte[]{1, 2, 3, 4}));
    }

    public static YsmReferenceStore.SnapshotResult awaitPersist(YsmReferenceStore store, YsmModelSnapshot snapshot) throws InterruptedException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            var result = store.persist(snapshot);
            if (result.state() == YsmReferenceStore.State.READY || result.state() == YsmReferenceStore.State.FAILED) return result;
            Thread.sleep(5);
        }
        fail("Timed out saving YSM reference snapshot");
        throw new AssertionError();
    }
}
