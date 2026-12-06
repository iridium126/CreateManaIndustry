package com.iridium126.createmanaindustry.client.particles.engine;

import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;

/** Render-thread snapshot. A config reload cannot split casting and receiving within a frame. */
public final class ModelShadowFrame {
    private static boolean casting=true;
    private static boolean receive=true;
    private ModelShadowFrame() {}
    public static boolean casting(){return casting;}
    public static String diagnosticLabel(){return casting?"FULL":"OFF";}
    public static boolean receivesShadows(){return receive;}
    public static boolean begin(){
        boolean next=ClientConfig.modelShadowCasting;
        boolean nextReceive=ClientConfig.particleReceiveShadows;
        boolean changed=next!=casting||nextReceive!=receive;
        casting=next;receive=nextReceive;
        return changed;
    }
}
