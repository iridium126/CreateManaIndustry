package com.iridium126.createmanaindustry.client.xessfg;

import com.iridium126.createmanaindustry.client.particles.engine.spatial.StormGpuDevices;
import com.iridium126.createmanaindustry.infrastructure.config.XessFgGpu;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class XessFgAdapters {
    public record Adapter(XessFgGpu selection, long luid, int vendor, int device) {
        public boolean arcA750() {
            return vendor == 0x8086 && device == 0x56a1;
        }

        public boolean xmxArc() {
            return vendor == 0x8086 && (device >> 8 == 0x56 || device >> 8 == 0xe2);
        }
    }

    private static List<Adapter> adapters;

    private XessFgAdapters() {}

    public static synchronized List<Adapter> discover() throws IOException {
        if (adapters != null) return adapters;
        var found = new ArrayList<Adapter>();
        for (var device : StormGpuDevices.discoverWindowsAdapters()) {
            var selection = new XessFgGpu(device.selection().uuid(), device.selection().label());
            found.add(new Adapter(selection, device.luid(), device.vendorId(), device.deviceId()));
        }
        adapters = found.stream().sorted(Comparator.comparingInt(XessFgAdapters::autoRank)
                .thenComparing(adapter -> adapter.selection().id())).toList();
        return adapters;
    }

    // Capability probes create real XeSS and XeLL contexts. Never run them for the config screen.
    private static List<Adapter> supported;

    static Adapter selectSupported(XessFgGpu selection) throws IOException {
        if (supported == null) supported = discover().stream()
                .filter(adapter -> XessFgNative.adapter(adapter.luid()) != 0).toList();
        return select(supported, selection);
    }

    static Adapter select(List<Adapter> devices, XessFgGpu selection) {
        return devices.stream().filter(device -> XessFgGpu.AUTO.equals(selection.id())
                        || device.selection().id().equals(selection.id()))
                .min(Comparator.comparingInt(XessFgAdapters::autoRank).thenComparing(device -> device.selection().id()))
                .orElseThrow(() -> new IllegalStateException("XeSS-FG adapter unavailable: " + selection.value()));
    }

    private static int autoRank(Adapter adapter) {
        if (adapter.arcA750()) return 0;
        return adapter.xmxArc() ? 1 : 2;
    }
}
