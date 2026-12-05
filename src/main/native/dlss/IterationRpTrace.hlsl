RaytracingAccelerationStructure scene : register(t0);

struct Segment {
    float3 origin;
    float minimum;
    float3 direction;
    float maximum;
};

struct Hit {
    float distance;
    uint instance;
    uint primitive;
    uint frontFace;
};

StructuredBuffer<Segment> segments : register(t1);
RWStructuredBuffer<Hit> intersections : register(u0);
ByteAddressBuffer metadata : register(t2);
cbuffer Batch : register(b0) { uint count; uint indirect; }

[numthreads(64, 1, 1)]
void trace(uint index : SV_DispatchThreadID) {
    if (index >= count || (indirect != 0 && index >= metadata.Load(12))) return;
    Segment segment = segments[index];
    if (!all(isfinite(float4(segment.origin, segment.minimum)))
            || !all(isfinite(float4(segment.direction, segment.maximum)))
            || !(segment.minimum >= 0.0 && segment.maximum > segment.minimum)
            || dot(segment.direction, segment.direction) <= 0.0) {
        Hit uncovered = {0.0, 0xffffffff, 0xffffffff, 2};
        intersections[index] = uncovered;
        return;
    }
    RayDesc ray;
    ray.Origin = segment.origin;
    ray.Direction = segment.direction;
    ray.TMin = segment.minimum;
    ray.TMax = segment.maximum;
    RayQuery<RAY_FLAG_FORCE_OPAQUE | RAY_FLAG_SKIP_PROCEDURAL_PRIMITIVES> query;
    query.TraceRayInline(scene, RAY_FLAG_NONE, 1, ray);
    while (query.Proceed()) {}
    Hit hit = { segment.maximum, 0xffffffff, 0xffffffff, 0 };
    if (query.CommittedStatus() == COMMITTED_TRIANGLE_HIT) {
        hit.distance = query.CommittedRayT();
        hit.instance = query.CommittedInstanceID();
        hit.primitive = query.CommittedPrimitiveIndex();
        hit.frontFace = query.CommittedTriangleFrontFace();
    }
    intersections[index] = hit;
}
