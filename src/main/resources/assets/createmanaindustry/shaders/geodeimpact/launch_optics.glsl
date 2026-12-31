// The same emissivity drives both diffuse light grids and the camera integral.
// T is a relative excitation temperature, not a calibrated atmospheric temperature.
float launchExtinction(vec4 s){
    return dot(s.yzw,vec3(.36,.64,1.18));
}

vec3 launchEmission(vec4 s){
    float t=s.x;
    float excitation=t*t;
    vec3 plasma=mix(vec3(.35,.025,1.),vec3(.024,.28,1.),smoothstep(.45,1.24,t));
    plasma=mix(plasma,vec3(.064,.71,1.),smoothstep(1.16,1.74,t));
    plasma=mix(plasma,vec3(.65,.94,1.),smoothstep(1.82,2.62,t));
    // Orange-red line emission from cooling vapour over a hot cream continuum.
    vec3 mineral=mix(vec3(1.,.035,.004),vec3(1.,.30,.023),smoothstep(.55,1.58,t));
    mineral=mix(mineral,vec3(1.,.79,.38),smoothstep(1.58,2.4,t));
    float recombination=s.y*excitation;
    float radiation=s.z*excitation*(.62+.42*excitation)*(.28+s.z);
    return plasma*recombination*1.05 + mineral*radiation*1.85;
}
