package com.iridium126.createmanaindustry.braid;

import io.wispforest.owo.braid.core.BraidWindowScheduler;
import io.wispforest.owo.braid.core.KeyModifiers;
import io.wispforest.owo.braid.core.events.CharInputEvent;
import io.wispforest.owo.braid.core.events.KeyPressEvent;
import io.wispforest.owo.braid.core.events.KeyReleaseEvent;
import io.wispforest.owo.braid.core.events.MouseButtonPressEvent;
import io.wispforest.owo.braid.core.events.MouseButtonReleaseEvent;
import io.wispforest.owo.braid.core.events.MouseScrollEvent;
import io.wispforest.owo.braid.display.BraidDisplayBinding;
import io.wispforest.owo.braid.util.BraidHudBinding;
import io.wispforest.owo.braid.util.BraidHudElement;
import io.wispforest.owo.braid.util.layers.BraidLayersBinding;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.event.GameShuttingDownEvent;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

@EventBusSubscriber(modid = "cmi_braid_compat", value = Dist.CLIENT)
public final class BraidClientEvents {
    private static final Set<BraidHudElement> HUD_ELEMENTS = Collections.newSetFromMap(new WeakHashMap<>());
    private static boolean joined;

    private BraidClientEvents() {
    }

    public static void registerHudElement(BraidHudElement element) {
        HUD_ELEMENTS.add(element);
        if (joined && element.app() == null) element.setupAppState();
    }

    @SubscribeEvent
    public static void login(ClientPlayerNetworkEvent.LoggingIn event) {
        joined = true;
        for (var element : HUD_ELEMENTS.toArray(BraidHudElement[]::new)) {
            if (element.app() == null) element.setupAppState();
        }
    }

    @SubscribeEvent
    public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        joined = false;
        for (var element : HUD_ELEMENTS.toArray(BraidHudElement[]::new)) {
            if (element.app() != null) element.resetAppState();
        }
    }

    @SubscribeEvent
    public static void shutdown(GameShuttingDownEvent event) {
        BraidWindowScheduler.cmi$shutdown(Minecraft.getInstance());
    }

    @SubscribeEvent
    public static void renderHud(RenderGuiEvent.Post event) {
        BraidHudBinding.cmi$render(event.getGuiGraphics(), event.getPartialTick());
    }

    @SubscribeEvent
    public static void renderDisplays(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) return;
        var poses = event.getPoseStack();
        var camera = event.getCamera().getPosition();
        var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        for (var display : BraidDisplayBinding.cmi$displays()) {
            if (!display.renderAutomatically) continue;
            var offset = display.quad.pos.subtract(camera);
            poses.pushPose();
            try {
                poses.translate(offset.x, offset.y, offset.z);
                display.render(poses, buffers, LightTexture.FULL_BRIGHT);
            } finally {
                poses.popPose();
            }
        }
    }

    @SubscribeEvent
    public static void initScreen(ScreenEvent.Init.Post event) {
        var screen = event.getScreen();
        if (((BraidScreenExtension) screen).owo$getBraidLayersState() == null) BraidLayersBinding.setupLayers(screen);
    }

    @SubscribeEvent
    public static void closeScreen(ScreenEvent.Closing event) {
        var extension = (BraidScreenExtension) event.getScreen();
        var app = extension.owo$getBraidLayersApp();
        if (app != null) {
            app.dispose();
            extension.owo$setBraidLayersState(null);
        }
    }

    @SubscribeEvent
    public static void keyPress(ScreenEvent.KeyPressed.Pre event) {
        if (BraidLayersBinding.tryHandleEvent(event.getScreen(),
                new KeyPressEvent(event.getKeyCode(), event.getScanCode(), event.getModifiers()))) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void keyRelease(ScreenEvent.KeyReleased.Pre event) {
        if (BraidLayersBinding.tryHandleEvent(event.getScreen(),
                new KeyReleaseEvent(event.getKeyCode(), event.getScanCode(), event.getModifiers()))) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void charInput(ScreenEvent.CharacterTyped.Pre event) {
        if (BraidLayersBinding.tryHandleEvent(event.getScreen(),
                new CharInputEvent(event.getCodePoint(), event.getModifiers()))) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void mousePress(ScreenEvent.MouseButtonPressed.Pre event) {
        if (BraidLayersBinding.tryHandleEvent(event.getScreen(),
                new MouseButtonPressEvent(event.getButton(), KeyModifiers.NONE))) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void mouseRelease(ScreenEvent.MouseButtonReleased.Pre event) {
        if (BraidLayersBinding.tryHandleEvent(event.getScreen(),
                new MouseButtonReleaseEvent(event.getButton(), KeyModifiers.NONE))) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void scroll(ScreenEvent.MouseScrolled.Pre event) {
        if (BraidLayersBinding.tryHandleEvent(event.getScreen(),
                new MouseScrollEvent(event.getScrollDeltaX(), event.getScrollDeltaY()))) event.setCanceled(true);
    }
}
