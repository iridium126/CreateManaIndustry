package com.iridium126.createmanaindustry.client.render.shaderpack;

import net.irisshaders.iris.shaderpack.programs.ProgramSource;
import java.util.ArrayList;
import java.util.regex.Pattern;

/** Isolated native sky variants keep the pack's math but cannot recurse into or publish the source rift. */
public final class NativeSkySources {
    private NativeSkySources() {}
    public static ProgramSource targetClouds(ProgramSource source,String family){
        var isolated=isolate(source,family);
        return com.iridium126.createmanaindustry.mixin.iris.NativeSkySourceAccess.cmi$copy(isolated.getName(),isolated.getVertexSource().orElse(null),
                isolated.getGeometrySource().orElse(null),isolated.getTessControlSource().orElse(null),isolated.getTessEvalSource().orElse(null),
                targetCloudFragment(isolated.getFragmentSource().orElseThrow()),isolated.getDirectives(),isolated.getParent());
    }
    /** Apply distance ownership after the pack's normal cloud shader without changing its outputs. */
    public static String targetCloudFragment(String source){
        String declarations="\nuniform mat4 CmiTargetInverseViewProjection;\n";
        if(!Pattern.compile("uniform\\s+sampler2D\\s+CmiJuliaHit\\s*;").matcher(ShaderPackInventory.code(source)).find())declarations+="uniform sampler2D CmiJuliaHit;\n";
        var main=ShaderPackInventory.unique(ShaderPackInventory.code(source),"void\\s+main\\s*\\(\\s*(?:void)?\\s*\\)");
        // Keep #extension directives before all added declarations on strict GLSL drivers.
        String next=source.substring(0,main.start())+declarations+"void cmiTargetCloudStock()"+source.substring(main.end());
        return next+"\nvoid main(){\nvec2 uv=gl_FragCoord.xy/vec2(textureSize(CmiJuliaHit,0)); float hit=texture(CmiJuliaHit,uv).r;\nvec4 p=CmiTargetInverseViewProjection*vec4(uv*2.0-1.0,gl_FragCoord.z*2.0-1.0,1.0);\nif(hit<=0.0||dot(p.xyz,p.xyz)<=hit*hit*p.w*p.w)discard;\ncmiTargetCloudStock();\n}\n";
    }
    public static ProgramSource isolate(ProgramSource source,String family) {
        return com.iridium126.createmanaindustry.mixin.iris.NativeSkySourceAccess.cmi$copy("cmi_target_"+source.getName(),source.getVertexSource().map(NativeSkySources::readOnly).orElse(null),
                source.getGeometrySource().map(NativeSkySources::readOnly).orElse(null),source.getTessControlSource().map(NativeSkySources::readOnly).orElse(null),source.getTessEvalSource().map(NativeSkySources::readOnly).orElse(null),
                isolate(source.getFragmentSource().orElseThrow(),family),source.getDirectives(),source.getParent());
    }
    public static String isolate(String source,String family) {
        if(family.equals("iteration-rp")){
            // The stock textured fallback also publishes into the source depth image.
            // Target clouds already use the private hardware depth attachment.
            source=source.replaceAll("(?m)^\\s*imageAtomicMin\\(img_depthtexS,\\s*ivec2\\(gl_FragCoord.xy\\),\\s*floatBitsToUint\\(gl_FragCoord.z\\)\\)\\s*;", "");
        }
        String next=readOnly(source);
        if(family.equals("complementary")&&source.contains("cmiRiftMain_"))next=clipTerminal(next);
        next=body(next,"cmiStormCloudActive","return false;");
        next=body(next,"cmiRayActive","return false;");
        next=body(next,"cmiCloudVisible","return true;");
        next=body(next,"cmiCloudLimit","return maximum;");
        next=body(next,"cmiNativeSky","return original;");
        // Camera effects are applied once by the source scene after the portal composition.
        next=next.replaceAll("\\buniform\\s+(float|int)\\s+(blindness|nightVision|darknessFactor|darknessLightFactor)\\s*;","const $1 $2 = 0;");
        // Deliberately unbound uniform defaults to zero. A constant zero would make otherwise guarded
        // native denseFogColor[isEyeInWater-2] expressions fail some drivers' static bounds checks.
        next=next.replaceAll("\\bisEyeInWater\\b","cmiTargetEyeInWater");
        if(family.equals("bliss")&&Pattern.compile("color\\s*\\*=\\s*vl\\.a\\s*\\*\\s*cloudAlpha\\s*;").matcher(ShaderPackInventory.code(next)).find()) {
            var anchor=ShaderPackInventory.unique(ShaderPackInventory.code(next),"color\\s*\\+=\\s*vl\\.rgb\\s*;");
            next=next.substring(0,anchor.end())+"\ngl_FragData[0]=vec4(1.0); gl_FragData[1]=vec4(clamp(color,0.0,68000.0),1.0); return;\n"+next.substring(anchor.end());
        }
        if(family.equals("iteration"))next=next.replaceAll("\\bLinearToCurve\\s*\\(\\s*finalComposite\\s*\\)","finalComposite");
        if(family.equals("iteration-rp")&&source.contains("cmiRiftMain_iterationRp")) {
            // The main pack's depthtexS is a custom image. Replay reads its own cleared depth.
            next=next.replaceAll("uintBitsToFloat\\s*\\(\\s*texelFetch\\(depthtexS,\\s*texelCoord,\\s*0\\)\\.x\\)",
                    "texelFetch(depthtex0, texelCoord, 0).x");
            if(!Pattern.compile("\\buniform\\s+sampler2D\\s+depthtex0\\s*;").matcher(ShaderPackInventory.code(next)).find())
                next=next.replaceFirst("\\bvoid\\s+main\\s*\\(", "uniform sampler2D depthtex0;\nvoid main(");
        }
        return next;
    }
    public static String clipTerminal(String source){
        var main=ShaderPackInventory.unique(ShaderPackInventory.code(source),"void\\s+main\\s*\\(\\s*(?:void)?\\s*\\)");
        String declaration="\nuniform int CmiTargetClip;\n";
        return source.substring(0,main.start())+declaration+"void cmiTargetUnclipped()"+source.substring(main.end())+"""

void main(){
 if(CmiTargetClip!=0){
  ivec2 size=textureSize(CmiJuliaHit,0),pixel=ivec2(gl_FragCoord.xy),q=(pixel/2)*2;
  bool keep=all(greaterThanEqual(q,((size-2)/2)*2));
  for(int y=-1;y<=2;y++)for(int x=-1;x<=2;x++)
   keep=keep||texelFetch(CmiJuliaHit,clamp(q+ivec2(x,y),ivec2(0),size-1),0).r>0.;
  if(!keep)discard;
 }
 cmiTargetUnclipped();
}
""";
    }
    private static String body(String source,String name,String body) {
        String code=ShaderPackInventory.code(source);
        var matcher=Pattern.compile("\\b(?:bool|float|vec3)\\s+"+name+"\\s*\\([^)]*\\)\\s*\\{").matcher(code);
        if(!matcher.find())return source;
        int start=matcher.end(),end=balanced(code,start-1,'{','}');
        ShaderPackInventory.require(!matcher.find(),"duplicate target sky helper "+name);
        return source.substring(0,start)+body+source.substring(end);
    }
    public static String readOnly(String source) {
        String code=ShaderPackInventory.code(source);
        // Selected native sky programs may read the pack's resources but must never publish into them.
        String writableCode=code.replaceAll("\\breadonly\\s+buffer\\b", "");
        ShaderPackInventory.require(!Pattern.compile("\\b(?:imageAtomic\\w*|atomicCounter\\w*|buffer)\\b").matcher(writableCode).find(),"target sky has unsupported shared storage writes");
        var matcher=Pattern.compile("\\bimageStore\\s*\\(").matcher(code);var edits=new ArrayList<int[]>();
        while(matcher.find())edits.add(new int[]{matcher.start(),balanced(code,matcher.end()-1,'(',')')+1});
        var next=new StringBuilder(source);for(int i=edits.size()-1;i>=0;i--)next.delete(edits.get(i)[0],edits.get(i)[1]);
        return next.toString();
    }
    private static int balanced(String code,int open,char left,char right) {
        int depth=0;
        for(int i=open;i<code.length();i++) {
            char c=code.charAt(i);
            if(c==left)depth++;
            if(c==right&&--depth==0)return i;
        }
        throw new IllegalArgumentException("Unbalanced target shader source");
    }
}
