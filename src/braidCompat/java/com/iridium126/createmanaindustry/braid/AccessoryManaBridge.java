package com.iridium126.createmanaindustry.braid;

import io.wispforest.accessories.api.AccessoriesCapability;
import io.wispforest.accessories.api.slot.SlotEntryReference;

import java.util.List;

public final class AccessoryManaBridge {
    private AccessoryManaBridge() {
    }

    public static List<SlotEntryReference> getEquipped(AccessoriesCapability capability) {
        // Accessories has no capability until a player is bound to an accessory holder.
        return capability == null ? List.of() : capability.getAllEquipped();
    }
}
