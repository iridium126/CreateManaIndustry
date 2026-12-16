package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.network.*;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StormMeleePacketTest {
    private final ResourceLocation dimension=ResourceLocation.parse("minecraft:overworld");
    private RegistryFriendlyByteBuf buffer(){return new RegistryFriendlyByteBuf(Unpooled.buffer(),RegistryAccess.EMPTY,ConnectionType.OTHER);}
    @Test void candidateRoundTripContainsOnlyIdentitySequenceAndGeometry() {
        var p=new ServerboundStormHitPacket(dimension,Long.MIN_VALUE,131071,9000,100000.123,128.5,-100000.321,100000.25f,128.75f,-100000.5f);
        var b=buffer();try{ServerboundStormHitPacket.STREAM_CODEC.encode(b,p);assertEquals(p,ServerboundStormHitPacket.STREAM_CODEC.decode(b));assertFalse(b.isReadable());}finally{b.release();}
        assertEquals(10,ServerboundStormHitPacket.class.getRecordComponents().length);
    }
    @Test void farWorldContactAndCenterKeepFractionalCoordinates() {
        var hit=new ServerboundStormHitPacket(dimension,1,7,1,29999872.125,1,-29999872.375,
                29999872.25,1,-29999872.5);
        var contact=new ServerboundStormWaveContactPacket(dimension,2,1,12,.6f,
                29999872.125,1,-29999872.375);
        var b=buffer();
        try {
            ServerboundStormHitPacket.STREAM_CODEC.encode(b,hit);
            ServerboundStormWaveContactPacket.STREAM_CODEC.encode(b,contact);
            assertEquals(hit,ServerboundStormHitPacket.STREAM_CODEC.decode(b));
            assertEquals(contact,ServerboundStormWaveContactPacket.STREAM_CODEC.decode(b));
            assertFalse(b.isReadable());
        } finally { b.release(); }
    }
    @Test void damageAndKnockbackAreNotByteClamped() {
        var p=new ClientboundStormDamagePacket(3,250.125f,8.25f,-4.125f,240,true,8,true,true,10,100000.123,80,-100000.321,dimension,77);
        var b=buffer();try{ClientboundStormDamagePacket.STREAM_CODEC.encode(b,p);assertEquals(p,ClientboundStormDamagePacket.STREAM_CODEC.decode(b));assertFalse(b.isReadable());}finally{b.release();}
    }
    @Test void invalidCandidateDoesNotDecode() {
        for(var p:new ServerboundStormHitPacket[]{new ServerboundStormHitPacket(dimension,1,-1,1,0,0,0,0,0,0),
                new ServerboundStormHitPacket(dimension,1,0,1,Double.NaN,0,0,0,0,0),
                new ServerboundStormHitPacket(dimension,1,0,1,0,0,0,0,Float.POSITIVE_INFINITY,0)}){
            var b=buffer();try{ServerboundStormHitPacket.STREAM_CODEC.encode(b,p);assertThrows(DecoderException.class,()->ServerboundStormHitPacket.STREAM_CODEC.decode(b));}finally{b.release();}
        }
    }
    @Test void sequenceIsIndependentOfWorldClockAndFloodIsBounded() {
        var attempts=new StormMelee.Attempts();assertTrue(attempts.claim(1000,1));
        assertFalse(attempts.claim(1000,2));assertFalse(attempts.claim(1001,2));
        assertTrue(attempts.claim(1001,3));
        for(int tick=1002;tick<1012;tick++)assertTrue(attempts.claim(tick,tick));
        assertFalse(attempts.claim(1012,1012));assertTrue(attempts.claim(1020,1020));
        assertFalse(attempts.claim(1021,Long.MIN_VALUE));
    }
}
