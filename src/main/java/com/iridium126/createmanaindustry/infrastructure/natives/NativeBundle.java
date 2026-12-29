package com.iridium126.createmanaindustry.infrastructure.natives;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;

/** Single-flight SDK file preparation. The render thread never waits for file I/O. */
public final class NativeBundle {
    private final String group, sdk;
    private final String[] names;
    private FutureTask<Path> task;

    public NativeBundle(String group, String sdk, String... names) {
        this.group = group;
        this.sdk = sdk;
        this.names = names.clone();
    }

    public synchronized Path poll(Path game) throws IOException {
        if (task == null) {
            var next = new FutureTask<>(() -> {
                var release = NativeInstaller.release(group);
                if (!sdk.equals(release.getProperty("sdk"))) throw new IOException("Unexpected " + group + " SDK");
                return NativeInstaller.prepare(game, group, group, release, names);
            });
            Thread.ofVirtual().name("CMI native " + group).start(next);
            task = next;
        }
        if (!task.isDone()) return null;
        if (task.state() == Future.State.FAILED)
            throw new IOException("Cannot prepare " + group, task.exceptionNow());
        return task.resultNow();
    }

    public synchronized void retryFailedPreparation() {
        if (task != null && task.state() == Future.State.FAILED) task = null;
    }
}
