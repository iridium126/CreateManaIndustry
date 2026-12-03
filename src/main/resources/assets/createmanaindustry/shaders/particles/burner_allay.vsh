#define CMI_HELD_DISPLAY mat4(1.0)
#pragma cmi_include chunks/allay_pose.glsl

layout(location = 0) in vec3 position;
layout(location = 1) in vec2 uv;
layout(location = 2) in float part;
layout(location = 3) in mat4 model;
layout(location = 7) in vec3 animation;

uniform mat4 uViewProjection;
out vec2 texCoord;
out float fogDistance;

void main() {
    cmiAllayAnimationValid = true;
    cmiAnimationDance = animation.y;
    cmiAnimationSpinProgress = animation.z;
    float yaw;
    mat4 pose = cmiAllayPartTransform(animation.x, 0.0, vec3(0.0),
            animation.y < 0.0 ? 0 : 1, int(part), yaw, 0.0);
    vec4 point = model * (pose * vec4(position, 1.0) / vec4(16.0, 16.0, 16.0, 1.0));
    texCoord = uv;
    fogDistance = length(point.xyz);
    gl_Position = uViewProjection * point;
}
