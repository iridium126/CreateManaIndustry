package com.iridium126.createmanaindustry.client.render.shaderpack;

/** Per-contract world-effect parameters; pack-specific constants live here instead of shader/path branches. */
public record WorldEffectContract(Exposure exposure, Radiance radiance) {
    public static final WorldEffectContract IDENTITY=new WorldEffectContract(Exposure.NONE,Radiance.UNITY);

    public WorldEffectContract {
        if(exposure==null||radiance==null)throw new IllegalArgumentException("missing world effect contract");
    }

    public record Exposure(int mode,int buffer,int texelX,int texelY,float storageScale,
            float baseScale,float minScale,float maxScale,String optionKey,float optionDefault) {
        public static final Exposure NONE=new Exposure(0,-1,0,0,1f,1f,1f,1f,"",0f);

        /** Pre-compensated radiance scale for the constant exposure fold (mode 2). */
        public float compensationScale(){
            if(mode!=2||baseScale<=0f)return 1f;
            double value=optionKey.isEmpty()?optionDefault:ActivePackOptions.doubleValue(optionKey,optionDefault);
            double scale=1.0/(baseScale*Math.pow(2.0,value));
            return (float)Math.max(minScale,Math.min(maxScale,scale));
        }
    }

    public record Radiance(float mistScale,float probeScale,float effectScale,float mistEmissionScale) {
        public static final Radiance UNITY=new Radiance(1f,1f,1f,1f);

        public float scale(WorldEffectPass pass){
            return pass.mist()?mistScale:pass.probe()?probeScale:effectScale;
        }
    }
}
