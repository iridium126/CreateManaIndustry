package com.iridium126.createmanaindustry.braid;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class FeyflowerExport {
    private static volatile boolean openingExportWorld;

    private FeyflowerExport() {
    }

    public static void openWorld(Minecraft client, Screen parent) {
        openingExportWorld = true;
        CreateWorldScreen.openFresh(client, parent);
    }

    public static boolean isTemporaryWorld(MinecraftServer server) {
        return openingExportWorld && server.isSingleplayer()
                && server.getWorldData().getLevelName().equals("Feyflower HTML Export Context");
    }

    public static void writeImage(NativeImage image, Path destination) throws IOException {
        Path parent = destination.getParent();
        if (parent != null) Files.createDirectories(parent);
        image.writeToFile(destination);
    }
}
