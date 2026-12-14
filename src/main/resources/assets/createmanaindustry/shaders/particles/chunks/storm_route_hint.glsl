// A shared first leg only. Quantization, collisions and moving geometry
// require a fresh body sweep from the consumer before accepting a hint.
#ifndef CMI_HINT_FN
#define CMI_HINT_FN
#endif
CMI_HINT_FN vec3 cmiHintCell(vec3 p) {
    return vec3(float(floor(p.x)),float(floor(p.y)),float(floor(p.z)));
}
CMI_HINT_FN uint cmiHintKey(vec3 p,vec3 forward,float scale,uint revision,uint frame) {
    vec3 cell=cmiHintCell(p);
    uint key=uint(int(cell.x))*73856093u^uint(int(cell.y))*19349663u^uint(int(cell.z))*83492791u;
    uint dir=uint(forward.x*2.f+2.5f)+5u*uint(forward.y*2.f+2.5f)+25u*uint(forward.z*2.f+2.5f);
    key^=dir*0x85ebca6bu^uint(scale*64.f)*0x9e3779b9u^revision^(frame>>3u)*0x27d4eb2du;
    key=(key^(key>>16u))*0x7feb352du;
    return (key^(key>>15u))|0x80000000u;
}
CMI_HINT_FN uint cmiHintPack(uint key,vec3 p,vec3 endPoint) {
    vec3 q=(endPoint-cmiHintCell(p))*2.f+vec3(16.5f,16.5f,16.5f);
    if(q.x<0.f||q.y<0.f||q.z<0.f||q.x>=32.f||q.y>=32.f||q.z>=32.f)return 0u;
    return (key&0xffff8000u)|uint(q.x)|(uint(q.y)<<5u)|(uint(q.z)<<10u);
}
CMI_HINT_FN vec3 cmiHintDelta(uint word,vec3 p) {
    vec3 q=vec3(float(word&31u),float((word>>5u)&31u),float((word>>10u)&31u));
    return cmiHintCell(p)-p+q*.5f-vec3(8.f,8.f,8.f);
}
CMI_HINT_FN float cmiDetourScore(uint member,uint option,float clear,float reach,
        vec3 direction,vec3 forward,vec3 previous) {
    float tie=float((member*1664525u+(option-1u)*1013904223u)&255u)*(.001f/255.f);
    return .65f*clear/reach+.25f*dot(direction,forward)+.1f*dot(direction,previous)+tie;
}
CMI_HINT_FN float cmiSearchDelay(bool returning,float last,float remaining) {
    return returning&&last>remaining+.025f?.30f:.10f;
}
CMI_HINT_FN uint cmiRetryTicks(uint failures) {
    return failures>=3u?40u:failures==2u?20u:10u;
}
#undef CMI_HINT_FN
