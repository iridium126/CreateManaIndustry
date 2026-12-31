package com.iridium126.createmanaindustry.content.allaystorm;
import java.io.*;
import java.util.*;
import com.iridium126.createmanaindustry.infrastructure.output.CMILog;
/** Versioned offline Poisson template. No search, exp or random sampling in the frame loop. */
public final class HelixTemplate {
 public static final float SPACING=1.4f;
 public static final int VERSION=1, SPEAR=2, COUNT=4096, CONE_SIZE=512, STRAND=CONE_SIZE/2;
 private static final float[] POINTS=load(VERSION,COUNT), SPEAR_POINTS=load(SPEAR,CONE_SIZE);
 private HelixTemplate(){}
 public static boolean available(){return available(VERSION);}
 public static boolean available(int template){
  return template==VERSION?POINTS.length==COUNT*3:template==SPEAR&&SPEAR_POINTS.length==CONE_SIZE*3;
 }
 // Both opposite arms contribute 256 consecutive seats to every cone.
 public static int squad(int template,int rank){return template==SPEAR?1+(rank%2048)/STRAND:0;}
 // A globally ready wave can still lack most of a single 512-member cone.
 // Apply the same 90% floor to each surviving pair of strands without new bitmaps.
 public static boolean conesReady(BitSet ready,BitSet eligible){
  for(int cone=0;cone<COUNT/CONE_SIZE;cone++){
   int missing=0,live=CONE_SIZE;
   for(int start=cone*STRAND;start<COUNT;start+=COUNT/2){
    for(int i=ready.nextClearBit(start);i<start+STRAND;i=ready.nextClearBit(i+1)){
     if(eligible.get(i))missing++;else live--;
    }
   }
   if(missing*10>live)return false;
  }
  return true;
 }
 public static float coordinate(int rank,int axis){return coordinate(VERSION,rank,axis);}
 public static float coordinate(int template,int rank,int axis){
  if(template==SPEAR)return SPEAR_POINTS[((rank/2048)*STRAND+rank%STRAND)*3+axis];
  if(template!=VERSION)throw new IllegalArgumentException("Unknown Helix template");
  return POINTS[rank*3+axis];
 }
 private record Cell(int x,int y,int z){}
 private static float[] load(int template,int count){
  try(var stream=HelixTemplate.class.getResourceAsStream("/data/createmanaindustry/helix-template-v"+template+".bin")){
   if(stream==null)throw new IOException("Missing helix template");var in=new DataInputStream(new BufferedInputStream(stream));if(in.readInt()!=template||in.readInt()!=count)throw new IOException("Helix template version");
   float[] points=new float[count*3];Map<Cell,List<Integer>> grid=new HashMap<>();
   for(int i=0;i<count;i++){for(int a=0;a<3;a++){points[i*3+a]=in.readFloat();if(!Float.isFinite(points[i*3+a]))throw new IOException("Nonfinite helix point");}
    float x=points[i*3],y=points[i*3+1],z=points[i*3+2];
    double u=template==SPEAR?1-x/30.:(32-x)/64.;
    double envelope=template==SPEAR?.9+8.35*u:.6*Math.pow(32/.6,u);
    if(u<0||u>1||Math.hypot(y,z)>envelope+.0001)throw new IOException("Helix envelope");
    var cell=new Cell((int)Math.floor(x/SPACING),(int)Math.floor(y/SPACING),(int)Math.floor(z/SPACING));
    for(int dx=-1;dx<=1;dx++)for(int dy=-1;dy<=1;dy++)for(int dz=-1;dz<=1;dz++)for(int j:grid.getOrDefault(new Cell(cell.x+dx,cell.y+dy,cell.z+dz),List.of())){
     double a=x-points[j*3],b=y-points[j*3+1],c=z-points[j*3+2];if(a*a+b*b+c*c<SPACING*SPACING-.00001)throw new IOException("Overlapping helix template");
    }grid.computeIfAbsent(cell,k->new ArrayList<>()).add(i);
   }if(in.read()!=-1)throw new IOException("Trailing helix template data");return points;
  }catch(IOException failure){com.iridium126.createmanaindustry.CreateManaIndustry.LOGGER.error(CMILog.STORM + "Invalid Helix template v"+template,failure);return new float[0];}
 }
}
