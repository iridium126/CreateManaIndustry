#version 450 core
in vec3 delta;
void main() {
    // Squared radial depth is continuous across faces and independent of animated radius.
    gl_FragDepth = dot(delta, delta) / 65536.0;
}
