package com.iridium126.createmanaindustry.content.allaystorm.network;

import com.iridium126.createmanaindustry.content.allaystorm.*;
import com.iridium126.createmanaindustry.infrastructure.network.ClientPayloadHandler;
import io.netty.handler.codec.DecoderException;
import java.util.BitSet;
import java.util.function.Consumer;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** One frozen regional column. No target entity or client-authored damage crosses this interface. */
public record ClientboundStormColumnPacket(ResourceLocation dimension,long epoch,int id,boolean abort,int seed,
        float start,float assemble,float touch,float bloomEnd,float end,double x,float y,double z,float gatherY,
        double centerX,double centerZ,float radius,int[] members,boolean resume) implements CustomPacketPayload {
    public ClientboundStormColumnPacket(ResourceLocation dimension,long epoch,int id,boolean abort,int seed,
            float start,float assemble,float touch,float bloomEnd,float end,double x,float y,double z,float gatherY,
            double centerX,double centerZ,float radius,int[] members){this(dimension,epoch,id,abort,seed,start,assemble,touch,bloomEnd,end,x,y,z,gatherY,centerX,centerZ,radius,members,false);}
    public ClientboundStormColumnPacket resuming(){return new ClientboundStormColumnPacket(dimension,epoch,id,abort,seed,start,assemble,touch,bloomEnd,end,x,y,z,gatherY,centerX,centerZ,radius,members,true);}
    private static final ClientPayloadHandler<ClientboundStormColumnPacket> CLIENT=new ClientPayloadHandler<>();
    public static final Type<ClientboundStormColumnPacket> TYPE=new Type<>(ResourceLocation.fromNamespaceAndPath("createmanaindustry","storm_column"));
    public static final StreamCodec<RegistryFriendlyByteBuf,ClientboundStormColumnPacket> STREAM_CODEC=StreamCodec.of(ClientboundStormColumnPacket::encode,ClientboundStormColumnPacket::decode);
    public ClientboundStormColumnPacket aborted(){return new ClientboundStormColumnPacket(dimension,epoch,id,true,seed,start,assemble,touch,bloomEnd,end,x,y,z,gatherY,centerX,centerZ,radius,members);}
    public ClientboundStormWavePacket snapshot(){
        return new ClientboundStormWavePacket(id,epoch,abort?3:0,seed,-1,5,1,64,start,assemble,touch,end,x,gatherY,z,radius,members,
            new float[]{(float)x,gatherY,(float)z,(float)x,y,(float)z},new float[]{(float)x,y,(float)z,bloomEnd},StarfallColumnRules.COLUMN_KIND,abort?6:3,new int[]{64},centerX,y,centerZ,0,1,start,0);
    }
    private static void encode(RegistryFriendlyByteBuf b,ClientboundStormColumnPacket p){
        b.writeResourceLocation(p.dimension);b.writeLong(p.epoch);b.writeVarInt(p.id);b.writeBoolean(p.abort);if(p.abort)return;
        b.writeBoolean(p.resume);b.writeVarInt(p.seed);for(float f:new float[]{p.start,p.assemble,p.touch,p.bloomEnd,p.end,p.y,p.gatherY,p.radius})b.writeFloat(f);
        b.writeDouble(p.x).writeDouble(p.z).writeDouble(p.centerX).writeDouble(p.centerZ);
        for(int member:p.members)b.writeVarInt(member);
    }
    private static ClientboundStormColumnPacket decode(RegistryFriendlyByteBuf b){
        var dim=b.readResourceLocation();long epoch=b.readLong();int id=b.readVarInt();boolean abort=b.readBoolean();
        if(id<=0||id>=1<<24)throw new DecoderException("Invalid column id");
        if(abort)return new ClientboundStormColumnPacket(dim,epoch,id,true,0,0,0,0,0,0,0,0,0,0,0,0,2,new int[0]);
        boolean resume=b.readBoolean();int seed=b.readVarInt();float[] f=new float[8];for(int i=0;i<f.length;i++){f[i]=b.readFloat();if(!Float.isFinite(f[i]))throw new DecoderException("Nonfinite column");}
        double x=b.readDouble(),z=b.readDouble(),cx=b.readDouble(),cz=b.readDouble();
        if(!(Math.abs(x)<=32e6 && Math.abs(z)<=32e6 && Math.abs(cx)<=32e6 && Math.abs(cz)<=32e6))
            throw new DecoderException("Invalid column coordinate");
        if(StormAttackMembers.elapsed(f[1],f[0])<=0||StormAttackMembers.elapsed(f[2],f[1])<=0||StormAttackMembers.elapsed(f[3],f[2])<StarfallColumnRules.BLOOM||StormAttackMembers.elapsed(f[4],f[3])<=0||StormAttackMembers.elapsed(f[4],f[0])<=0||StormAttackMembers.elapsed(f[4],f[0])>600||f[7]<2||f[7]>AllayStormData.RADIUS_MAX)
            throw new DecoderException("Invalid column geometry or schedule");
        int[] roster=new int[64];BitSet seen=new BitSet();for(int i=0;i<64;i++){int m=b.readVarInt();if(m<0||m>=StormAttackMembers.MAX_MEMBERS||seen.get(m))throw new DecoderException("Invalid column roster");seen.set(m);roster[i]=m;}
        return new ClientboundStormColumnPacket(dim,epoch,id,false,seed,f[0],f[1],f[2],f[3],f[4],x,f[5],z,f[6],cx,cz,f[7],roster,resume);
    }
    @Override public Type<? extends CustomPacketPayload> type(){return TYPE;}
    public static void installClientHandler(Consumer<? super ClientboundStormColumnPacket> handler){CLIENT.install(handler);}
    public static void handle(ClientboundStormColumnPacket p,IPayloadContext ctx){ctx.enqueueWork(()->CLIENT.dispatch(p));}
}
