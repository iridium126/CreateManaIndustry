import com.iridium126.createmanaindustry.client.allaystorm.rift.*;
import com.iridium126.createmanaindustry.client.render.shaderpack.NativeSkySources;
import com.iridium126.createmanaindustry.infrastructure.config.RiftCulling;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.*;
import java.nio.file.*;
import java.util.*;

/** Executes production conditional transfers and fragment clip wrapper in a hidden context. */
public class RiftVisibilityGpuValidation {
 static int checks;
 static void check(boolean v,String why){checks++;if(!v)throw new AssertionError(why);}
 static void field(String name,Object value)throws Exception{var f=RiftVisibility.class.getDeclaredField(name);f.setAccessible(true);f.set(null,value);}
 static int shader(int type,String source){int s=GL20.glCreateShader(type);GL20.glShaderSource(s,source);GL20.glCompileShader(s);check(GL20.glGetShaderi(s,GL20.GL_COMPILE_STATUS)!=0,GL20.glGetShaderInfoLog(s));return s;}
 static int program(String fragment){int p=GL20.glCreateProgram();for(int s:new int[]{shader(GL20.GL_VERTEX_SHADER,"#version 150\nvoid main(){vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);gl_Position=vec4(p*2.-1.,0,1);}"),shader(GL20.GL_FRAGMENT_SHADER,fragment)}){GL20.glAttachShader(p,s);GL20.glDeleteShader(s);}GL20.glLinkProgram(p);check(GL20.glGetProgrami(p,GL20.GL_LINK_STATUS)!=0,GL20.glGetProgramInfoLog(p));return p;}
 static int texture(int format,int w,int h,int external,float[] data){int t=GL11.glGenTextures();GL11.glBindTexture(GL11.GL_TEXTURE_2D,t);GL11.glTexImage2D(GL11.GL_TEXTURE_2D,0,format,w,h,0,external,GL11.GL_FLOAT,data);GL11.glTexParameteri(GL11.GL_TEXTURE_2D,GL11.GL_TEXTURE_MIN_FILTER,GL11.GL_NEAREST);GL11.glTexParameteri(GL11.GL_TEXTURE_2D,GL11.GL_TEXTURE_MAG_FILTER,GL11.GL_NEAREST);return t;}
 static void clippedMasks(int vao,int fbo)throws Exception{
  int p=program(NativeSkySources.clipTerminal("#version 150\nuniform sampler2D CmiJuliaHit;out vec4 color;void main(){color=vec4(.5,.6,.7,1);}"));
  GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER,fbo);GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,GL30.GL_DEPTH_ATTACHMENT,GL11.GL_TEXTURE_2D,0,0);GL11.glDisable(GL11.GL_DEPTH_TEST);GL11.glDisable(GL11.GL_SCISSOR_TEST);GL30.glBindVertexArray(vao);
  for(int size:new int[]{31,32,63})for(int pattern=0;pattern<6;pattern++)for(boolean clip:new boolean[]{false,true}){
   float[] hits=new float[size*size];Arrays.fill(hits,-1);
   for(int y=0;y<size;y++)for(int x=0;x<size;x++)if(pattern==1||pattern==2&&x==size/2&&y==size/2||pattern==3&&x==0&&y==0||pattern==4&&x==size-1&&y==size-1||pattern==5&&x==y)hits[y*size+x]=10;
   int output=texture(GL30.GL_RGBA32F,size,size,GL11.GL_RGBA,null),hit=texture(GL30.GL_R32F,size,size,GL11.GL_RED,hits);
   GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,GL30.GL_COLOR_ATTACHMENT0,GL11.GL_TEXTURE_2D,output,0);GL11.glViewport(0,0,size,size);
   GL13.glActiveTexture(GL13.GL_TEXTURE0);GL11.glBindTexture(GL11.GL_TEXTURE_2D,hit);GL20.glUseProgram(p);GL20.glUniform1i(GL20.glGetUniformLocation(p,"CmiJuliaHit"),0);GL20.glUniform1i(GL20.glGetUniformLocation(p,"CmiTargetClip"),clip?1:0);
   GL30.glClearBufferfv(GL11.GL_COLOR,0,new float[]{0,0,0,0});GL11.glDrawArrays(GL11.GL_TRIANGLES,0,3);
   float[] pixels=new float[size*size*4];GL11.glReadPixels(0,0,size,size,GL11.GL_RGBA,GL11.GL_FLOAT,pixels);
   for(int y=0;y<size;y++)for(int x=0;x<size;x++){
    boolean required=!clip||x/2>=(size-2)/2&&y/2>=(size-2)/2;
    // Each member of a derivative quad must retain the bilinear halo of every member.
    for(int qy=y/2*2;qy<y/2*2+2;qy++)for(int qx=x/2*2;qx<x/2*2+2;qx++)for(int dy=-1;dy<=1;dy++)for(int dx=-1;dx<=1;dx++)if(hits[Math.clamp(qy+dy,0,size-1)*size+Math.clamp(qx+dx,0,size-1)]>0)required=true;
    check(pixels[(y*size+x)*4]==(required?.5f:0),"current pixels/halo/quad/history; size="+size+" pattern="+pattern+" clip="+clip);
   }
   GL11.glDeleteTextures(output);GL11.glDeleteTextures(hit);
  }
  GL20.glDeleteProgram(p);
 }
 static void silhouette(int vao,int fbo,int color,int depth)throws Exception{
  var frameInputs=com.iridium126.createmanaindustry.client.render.scene.WorldFrameInputs.INSTANCE;
  var begin=frameInputs.getClass().getDeclaredMethod("begin",long.class);begin.setAccessible(true);begin.invoke(frameInputs,1L);
  frameInputs.opaque(depth,32,32);
  var projection=new org.joml.Matrix4f().perspective(1,1,.05f,100);
  var frame=RiftRenderFrame.begin(1,32,32,0,net.minecraft.world.phys.Vec3.ZERO,new org.joml.Matrix4f(),projection);
  field("owner",frame);field("mode",RiftCulling.FRUSTUM_DEPTH);field("visible",true);
  var prepare=RiftVisibility.class.getDeclaredMethod("prepareProjection",int.class,org.joml.Matrix4fc.class,int.class,int.class);
  var raster=RiftVisibility.class.getDeclaredMethod("raster",Runnable.class,boolean.class);
  prepare.setAccessible(true);raster.setAccessible(true);
  String fragment=Files.readString(Path.of("src/main/resources/assets/createmanaindustry/shaders/core/julia_projection.fsh"));
  int v=shader(GL20.GL_VERTEX_SHADER,"#version 150\nout vec3 relativePosition;void main(){vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);gl_Position=vec4(p*2.-1.,0,1);relativePosition=vec3(p,-10.);}");
  int f=shader(GL20.GL_FRAGMENT_SHADER,fragment);
  int program=GL20.glCreateProgram();GL20.glAttachShader(program,v);GL20.glAttachShader(program,f);GL20.glLinkProgram(program);
  check(GL20.glGetProgrami(program,GL20.GL_LINK_STATUS)!=0,GL20.glGetProgramInfoLog(program));
  GL20.glDeleteShader(v);GL20.glDeleteShader(f);
  int hit=texture(GL30.GL_R32F,32,32,GL11.GL_RED,null), maskFbo=GL30.glGenFramebuffers();
  GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER,maskFbo);
  GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,GL30.GL_COLOR_ATTACHMENT0,GL11.GL_TEXTURE_2D,hit,0);
  GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);GL11.glViewport(0,0,32,32);
  GL20.glUseProgram(program);
  GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(program,"View"),false,new org.joml.Matrix4f().get(new float[16]));
  GL20.glUniform4f(GL20.glGetUniformLocation(program,"Shape"),0,0,-10,2);
  GL20.glUniform2f(GL20.glGetUniformLocation(program,"ProjectionStyle"),0,1);
  GL30.glBindVertexArray(vao);GL11.glDisable(GL11.GL_DEPTH_TEST);
  for(int scene=0;scene<3;scene++){
   float[] values=new float[32*32];Arrays.fill(values,scene==1?1f:.3f);
   if(scene==2)values[16*32+17]=1f;
   GL45.glTextureSubImage2D(depth,0,0,0,32,32,GL11.GL_DEPTH_COMPONENT,GL11.GL_FLOAT,values);
   GL30.glClearBufferfv(GL11.GL_COLOR,0,new float[]{-1,0,0,0});
   check((boolean)prepare.invoke(null,program,projection,32,32),"actual silhouette depth admission");
   raster.invoke(null,(Runnable)()->GL11.glDrawArrays(GL11.GL_TRIANGLES,0,3),true);
   GL45.glGetTextureImage(hit,0,GL11.GL_RED,GL11.GL_FLOAT,values);
   int visible=0;for(float hitDistance:values)if(hitDistance>0)visible++;
   check(visible==(scene==0?0:scene==1?1024:1),"exact silhouette and single-pixel opening");
   // Complete the query explicitly in this offscreen fixture. Texture readback does not guarantee query availability.
   var query=RiftVisibility.class.getDeclaredField("query");query.setAccessible(true);
   GL15.glGetQueryObjecti(query.getInt(null),GL15.GL_QUERY_RESULT);
   check(RiftVisibility.fullyOccluded()==(scene==0),"target preparation omitted only for completely covered silhouette");
   GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER,fbo);GL30.glClearBufferfv(GL11.GL_COLOR,0,new float[]{.25f,0,0,1});
   try(var scope=RiftVisibility.depth(true,depth)){
    check(RiftVisibility.conditional(),"query and silhouette from the same frame");
    GL30.glClearBufferfv(GL11.GL_COLOR,0,new float[]{.75f,0,0,1});
   }
   float[] pixel=new float[4];GL11.glReadPixels(16,16,1,1,GL11.GL_RGBA,GL11.GL_FLOAT,pixel);
   check(pixel[0]==(scene==0?.25f:.75f),"fully hidden target or visible target");
   GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER,maskFbo);
  }
  GL20.glUseProgram(0);GL20.glDeleteProgram(program);GL30.glDeleteFramebuffers(maskFbo);GL11.glDeleteTextures(hit);
  GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER,fbo);
  field("owner",null);
 }
 static void mrtIsolation(int depth){
  int second=texture(GL30.GL_RGBA32F,32,32,GL11.GL_RGBA,null);
  GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,GL30.GL_COLOR_ATTACHMENT1,GL11.GL_TEXTURE_2D,second,0);GL20.glDrawBuffers(new int[]{GL30.GL_COLOR_ATTACHMENT0,GL30.GL_COLOR_ATTACHMENT1});GL11.glColorMask(true,true,true,true);GL30.glClearBufferfv(GL11.GL_COLOR,1,new float[]{.375f,.5f,.625f,1});
  GL30.glColorMaski(1,false,true,false,true);
  try(var scope=RiftVisibility.depth(true,depth)){}catch(Exception e){throw new RuntimeException(e);}
  GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT1);float[] value=new float[4];GL11.glReadPixels(16,16,1,1,GL11.GL_RGBA,GL11.GL_FLOAT,value);check(value[0]==.375f&&value[1]==.5f&&value[2]==.625f,"occlusion proxy cannot pollute other MRT attachments");
  var mask=org.lwjgl.BufferUtils.createByteBuffer(4);GL30.glGetBooleani_v(GL11.GL_COLOR_WRITEMASK,1,mask);check(mask.get(0)==0&&mask.get(1)!=0&&mask.get(2)==0&&mask.get(3)!=0,"independent MRT masks restored");
  GL30.glColorMaski(1,true,true,true,true);GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,GL30.GL_COLOR_ATTACHMENT1,GL11.GL_TEXTURE_2D,0,0);GL11.glDeleteTextures(second);
 }
 public static void main(String[] args)throws Exception{
  long window=GpuValidationSupport.open("Rift conditional regression");check(window!=0,"window");
  try{
   com.mojang.blaze3d.systems.RenderSystem.initRenderThread();
   int vao=GL30.glGenVertexArrays();GL30.glBindVertexArray(vao);
   int color=texture(GL30.GL_RGBA32F,32,32,GL11.GL_RGBA,null),depth=texture(GL30.GL_DEPTH_COMPONENT32F,32,32,GL11.GL_DEPTH_COMPONENT,null),copy=texture(GL30.GL_RGBA32F,32,32,GL11.GL_RGBA,null),fbo=GL30.glGenFramebuffers();
   GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER,fbo);GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,GL30.GL_COLOR_ATTACHMENT0,GL11.GL_TEXTURE_2D,color,0);GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,GL30.GL_DEPTH_ATTACHMENT,GL11.GL_TEXTURE_2D,depth,0);GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);GL11.glViewport(0,0,32,32);
   field("visible",true);field("mode",RiftCulling.FRUSTUM_DEPTH);field("rectangle",new float[]{-1,-1,1,1,.4f});
   silhouette(vao,fbo,color,depth);
   int clipped=program(NativeSkySources.clipTerminal("#version 150\nuniform sampler2D CmiJuliaHit;out vec4 color;void main(){color=vec4(.5,.6,.7,1);}"));
   for(int coordinate:new int[]{0,15,31}){
    float[] hits=new float[1024];Arrays.fill(hits,-1);hits[coordinate*32+coordinate]=10;int hit=texture(GL30.GL_R32F,32,32,GL11.GL_RED,hits);
    GL13.glActiveTexture(GL13.GL_TEXTURE0);GL11.glBindTexture(GL11.GL_TEXTURE_2D,hit);GL20.glUseProgram(clipped);GL20.glUniform1i(GL20.glGetUniformLocation(clipped,"CmiJuliaHit"),0);GL20.glUniform1i(GL20.glGetUniformLocation(clipped,"CmiTargetClip"),1);GL11.glDisable(GL11.GL_DEPTH_TEST);GL30.glBindVertexArray(vao);GL30.glClearBufferfv(GL11.GL_COLOR,0,new float[]{0,0,0,0});GL11.glDrawArrays(GL11.GL_TRIANGLES,0,3);
    float[] image=new float[4096];GL11.glReadPixels(0,0,32,32,GL11.GL_RGBA,GL11.GL_FLOAT,image);
    for(int y=Math.max(0,coordinate-1);y<=Math.min(31,coordinate+1);y++)for(int x=Math.max(0,coordinate-1);x<=Math.min(31,coordinate+1);x++)check(image[(y*32+x)*4]==.5f,"filter halo missing");
    check(image[(31*32+31)*4]==.5f,"global history pixel missing");GL11.glDeleteTextures(hit);
   }
   mrtIsolation(depth);clippedMasks(vao,fbo);
   check(GL11.glGetError()==0,"GL errors");RiftVisibility.close();RiftTargetTransfer.close();
   Path out=Path.of(System.getProperty("cmi.benchmark.output"));Files.createDirectories(out);Files.writeString(out.resolve("rift-visibility.txt"),"checks="+checks+"\nSynthetic correctness only; no client FPS claim.\n");System.out.println("Rift visibility GPU: "+checks+" checks passed");
  }finally{GpuValidationSupport.close(window);}
 }
}
