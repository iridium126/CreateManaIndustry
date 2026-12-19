#version 450 core
layout(location=0) in vec4 vertex;
layout(location=0) uniform mat4 localToSource;
layout(location=4) uniform int excludedCell;
layout(location=5) uniform int face;
out vec3 delta;

void main() {
    delta = (localToSource * vec4(vertex.xyz, 1.0)).xyz;
    if (int(vertex.w) == excludedCell) {
        gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
        return;
    }
    // OpenGL cube face order and texture orientation. Clip just behind the emitter.
    vec3 p;
    if (face == 0) p = vec3(-delta.z, -delta.y,  delta.x);
    else if (face == 1) p = vec3( delta.z, -delta.y, -delta.x);
    else if (face == 2) p = vec3( delta.x,  delta.z,  delta.y);
    else if (face == 3) p = vec3( delta.x, -delta.z, -delta.y);
    else if (face == 4) p = vec3( delta.x, -delta.y,  delta.z);
    else p = vec3(-delta.x, -delta.y, -delta.z);
    gl_Position = vec4(p.xy, p.z - 0.002, p.z);
}
