package com.iridium126.createmanaindustry.infrastructure.natives;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class NativeInstallerTest {
    @TempDir Path root;
    private static final String DLL = "test.dll";
    private final byte[] binary = new byte[131073];
    private final Properties release = new Properties();
    private final AtomicInteger opens = new AtomicInteger();

    NativeInstallerTest() throws IOException {
        release.setProperty(DLL, NativeInstaller.digest(new ByteArrayInputStream(binary)));
    }

    private Path prepare() throws IOException {
        return NativeInstaller.install(root, "test", release, name -> {
            opens.incrementAndGet();
            return new ByteArrayInputStream(binary);
        }, DLL);
    }

    @Test void cacheHitSkipsResourceAndSameSizeCorruptionIsRepaired() throws IOException {
        Path directory = prepare();
        assertEquals(directory, prepare());
        assertEquals(1, opens.get());
        byte[] damaged = binary.clone();
        damaged[65536] = 1;
        Files.write(directory.resolve(DLL), damaged);
        assertEquals(directory, prepare());
        assertArrayEquals(binary, Files.readAllBytes(directory.resolve(DLL)));
        assertEquals(2, opens.get());
    }

    @Test void badSourceNeverReplacesTargetOrLeavesTemporaryFile() throws IOException {
        Path directory = prepare();
        Path target = directory.resolve(DLL);
        Files.writeString(target, "damaged");
        assertThrows(IOException.class, () -> NativeInstaller.install(root, "test", release,
                name -> new ByteArrayInputStream(new byte[1]), DLL));
        assertEquals("damaged", Files.readString(target));
        try (var files = Files.list(directory)) {
            assertFalse(files.anyMatch(file -> file.toString().endsWith(".tmp")));
        }
    }

    @Test void malformedHashFailsBeforeExtraction() {
        release.setProperty(DLL, "bad");
        assertThrows(IOException.class, this::prepare);
        assertEquals(0, opens.get());
    }

    @Test void sameVersionNewBytesGetIndependentDirectory() throws IOException {
        Path old = prepare();
        binary[0] = 1;
        release.setProperty(DLL, NativeInstaller.digest(new ByteArrayInputStream(binary)));
        assertNotEquals(old, prepare());
        assertEquals(0, Files.readAllBytes(old.resolve(DLL))[0]);
    }

    @Test void concurrentPreparationExtractsOnlyOnce() throws Exception {
        try (var pool = Executors.newFixedThreadPool(4)) {
            var tasks = pool.invokeAll(java.util.Collections.nCopies(8, (java.util.concurrent.Callable<Path>) this::prepare));
            for (var task : tasks) assertEquals(tasks.getFirst().get(), task.get());
        }
        assertEquals(1, opens.get());
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    @org.junit.jupiter.api.Timeout(30)
    void backgroundPreparationIsReusableAndDoesNotLoadJni() throws Exception {
        NativeBundle bundle = new NativeBundle("xessfg", "3.0.2", "libxell.dll", "libxess_fg.dll", "CmiXessFg.dll");
        Path path;
        while ((path = bundle.poll(root)) == null) Thread.sleep(5);
        assertSame(path, bundle.poll(root));
        assertTrue(Files.isRegularFile(path.resolve("libxess_fg.dll")));
        assertFalse(Files.exists(path.getParent().getParent().resolve("dlss")));
    }

    @Test void verifyAllEightEmbeddedDlls() throws IOException {
        verify("particles", "CmiParticleOptix.dll", "CmiParticleDxr.dll");
        verify("dlss", "CmiDlssSr.dll", "nvngx_dlss.dll");
        verify("xessfg", "CmiXessFg.dll", "libxell.dll", "libxess_fg.dll");
        verify("sable_lift", "cmi_sable_lift.dll");
    }

    private void verify(String group, String... names) throws IOException {
        var props = NativeInstaller.release(group);
        for (String name : names) {
            String key = group.equals("sable_lift") ? "companion.dll.sha256" : name;
            try (var in = getClass().getResourceAsStream("/native/" + group + "/windows-x86_64/" + name)) {
                assertNotNull(in, name);
                assertEquals(NativeInstaller.checksum(props, key), NativeInstaller.digest(in), name);
            }
        }
    }
}
