// Native Conjure records use p2.xyz for the last tick's start position.
// p2.w holds the spawn RGB in its low 24 bits and gravity in its sign bit.
bool cmiNativeHexStyle(float style){return style>3.5&&style<5.5;}
float cmiPackHexColor(vec3 color,bool gravity){
    return uintBitsToFloat(0x3f000000u|packUnorm4x8(vec4(color,0.))|(gravity?0x80000000u:0u));
}
vec3 cmiUnpackHexColor(float packedColor){return unpackUnorm4x8(floatBitsToUint(packedColor)).rgb;}
