#pragma once
#include "CameraTimeline.h"
#include "PresentPacer.h"
#include <d3dcompiler.h>
#include <d3d12.h>
#include <wrl/client.h>

namespace cmi::xessfg::pacing {
using Microsoft::WRL::ComPtr;
constexpr unsigned SnapshotCount = MaxGroups + 1;

// Screen-space camera coordinates: right, down, forward. Inverse map each output ray.
// The SDK image already contains UI. Keep differing HUD pixels at their screen position
// and replace moving copies of them with the real frame's HUD-less background.
inline constexpr char WarpShader[] = R"(
Texture2D<float4> image : register(t0);
Texture2D<float4> finalColor : register(t1);
Texture2D<float4> world : register(t2);
Texture2D<float4> previousWorld : register(t3);
Texture2D<float> hud : register(t4);
SamplerState linearClamp : register(s0);
cbuffer Rotation : register(b0) {
    float sy, cy, sp, cp, st, ct, fx, fy;
    float hs, hc, hp, hpc, hfx, hfy, historyValid, realFrame;
    float cropX, cropY, requestYaw, requestPitch;
    float4 excess;
    float appliedYaw, appliedPitch, invW, invH;
    float bs, bc, bp, bpc;
    float bfx, bfy, compensation, poseTrusted;
}
float4 vs(uint id : SV_VertexID) : SV_Position {
    return float4(id == 2 ? 3 : -1, id == 1 ? -3 : 1, 0, 1);
}
float maskPS(float4 pixel : SV_Position) : SV_Target {
    int3 p = int3(pixel.xy,0);
    return any(abs(finalColor.Load(p).rgb-world.Load(p+int3(cropX,cropY,0)).rgb)>2.5/255) ? 1 : 0;
}
// C1 edge roll-off. The last valid texel is reached only at the outermost ray.
// The slope stays positive since excess <= .085 and shoulder = 2 * excess.
float2 compressEdge(float2 uv, float2 excess, float2 halfPixel) {
    float2 e = excess + halfPixel;
    float2 t = saturate((2*e+halfPixel-uv)/(3*e));
    return uv + e*t*t;
}
// Keep the B lookup continuous across the full guard boundary. Cross-fade
// colors, since interpolating distant UVs can fold the last few texels.
float4 worldEdge(float2 r, float down, float2 safe, float2 size) {
    float f = ct - r.y*st;
    float z = bc*f - bs*r.x;
    float3 b = float3(bc*r.x+bs*f,bpc*down-bp*z,bp*down+bpc*z);
    float2 buv = .5 + .5*float2(bfx,bfy)*b.xy/max(b.z,.001);
    float2 inset = min(buv,1-buv)*size;
    float w = b.z > 0 ? saturate(min(inset.x,inset.y)*.125) : 0;
    [branch] if (w >= 1) return world.SampleLevel(linearClamp,buv,0);
    float4 fallback = world.SampleLevel(linearClamp,safe,0);
    if (w <= 0) return fallback;
    return lerp(fallback,world.SampleLevel(linearClamp,buv,0),w);
}
float4 shade(float4 pixel, bool real) {
    float2 size = 1/float2(invW,invH);
    float2 offset = round(.5 * size * (1-float2(cropX,cropY)));
    int2 dst = int2(pixel.xy);
    if (hud.Load(int3(dst,0))>0) return finalColor.Load(int3(dst,0));
    float2 focal = float2(fx,fy);
    float2 r = ((pixel.xy+offset) * 2 / size - 1) / focal;
    float down = r.y * ct + st;
    float forward = ct - r.y * st;
    float right = cy * r.x + sy * forward;
    forward = cy * forward - sy * r.x;
    float3 old = float3(right, cp * down - sp * forward, sp * down + cp * forward);
    float2 uv = .5 + .5 * focal * old.xy / max(old.z,.001);
    float2 halfPixel = .5 / size;
    float2 safe = compressEdge(uv, excess.xy, halfPixel);
    safe = 1-compressEdge(1-safe, excess.zw, halfPixel);
    [branch] if (any(uv < 0) || any(uv > 1)) {
        float4 bg = real ? world.SampleLevel(linearClamp,safe,0) : worldEdge(r,down,safe,size);
        // Only expose valid world samples. Fade at both seams over two texels.
        if (historyValid > 0) {
            float f = ct - r.y * st;
            float z = hc * f - hs * r.x;
            float3 a = float3(hc*r.x + hs*f, hpc*down - hp*z, hp*down + hpc*z);
            float2 ha = .5 + .5 * float2(hfx,hfy) * a.xy / max(a.z,.001);
            float2 inset = min(ha,1-ha) * size;
            float2 outside = max(-uv,uv-1) * size;
            float fade = saturate(.5 * min(min(inset.x,inset.y),max(outside.x,outside.y)));
            if (a.z > 0 && fade > 0) return lerp(bg,previousWorld.SampleLevel(linearClamp,ha,0),fade);
        }
        return bg;
    }
    if (real)
        return world.SampleLevel(linearClamp,safe,0);
    // SDK pixels cover only the center. Project the exposed strip into B;
    // never repeat the last SDK texel across the guard.
    float2 center = (safe-.5)/float2(cropX,cropY)+.5;
    float2 margin = min(center,1-center)*size*float2(cropX,cropY);
    float blend = saturate(min(margin.x,margin.y)*.25);
    if (blend > 0 && hud.SampleLevel(linearClamp,center,0)>0)
        return world.SampleLevel(linearClamp,safe,0);
    [branch] if (blend >= 1) return image.SampleLevel(linearClamp,center,0);
    float4 edge = worldEdge(r,down,safe,size);
    if (blend <= 0) return edge;
    return lerp(edge,image.SampleLevel(linearClamp,center,0),blend);
}
float4 ps(float4 p : SV_Position) : SV_Target { return shade(p,false); }
float4 realPS(float4 p : SV_Position) : SV_Target { return shade(p,true); }
)";

class FrameWarp {
    ComPtr<ID3D12RootSignature> root_;
    ComPtr<ID3D12PipelineState> state_, realState_, maskState_;
    ComPtr<ID3D12Resource> masks_[SnapshotCount];
    UINT maskBase_ = 0;
    ComPtr<ID3D12DescriptorHeap> views_, targets_;
    ComPtr<ID3D12Resource> snapshots_[SnapshotCount][2];
    UINT stride_ = 0, targetStride_ = 0, images_ = 0;
    D3D12_GPU_DESCRIPTOR_HANDLE view(UINT index) const {
        return {views_->GetGPUDescriptorHandleForHeapStart().ptr + index * stride_};
    }
public:
    static HRESULT compile(const char* entry, const char* target, ID3DBlob** blob) {
        return D3DCompile(WarpShader, sizeof(WarpShader)-1, "FrameWarp", nullptr, nullptr, entry, target,
                          D3DCOMPILE_OPTIMIZATION_LEVEL3, 0, blob, nullptr);
    }
    template<class Images, class Buffers>
    bool initialize(ID3D12Device* device, const Images& images, UINT count, const Buffers& buffers, UINT padX, UINT padY) {
        images_ = count;
        auto desc = images[0].texture->GetDesc();
        if (desc.Format != DXGI_FORMAT_R8G8B8A8_UNORM ||
            !(desc.Flags & D3D12_RESOURCE_FLAG_ALLOW_RENDER_TARGET) ||
            (images[0].texture->GetDesc().Flags & D3D12_RESOURCE_FLAG_DENY_SHADER_RESOURCE)) return false;
        D3D12_DESCRIPTOR_RANGE ranges[4]{
            {D3D12_DESCRIPTOR_RANGE_TYPE_SRV,1,0,0,0}, {D3D12_DESCRIPTOR_RANGE_TYPE_SRV,2,1,0,0},
            {D3D12_DESCRIPTOR_RANGE_TYPE_SRV,1,3,0,0}, {D3D12_DESCRIPTOR_RANGE_TYPE_SRV,1,4,0,0}};
        D3D12_ROOT_PARAMETER params[5]{};
        for (UINT i=0;i<4;i++) {
            params[i].ParameterType = D3D12_ROOT_PARAMETER_TYPE_DESCRIPTOR_TABLE;
            params[i].DescriptorTable = {1,&ranges[i]};
            params[i].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;
        }
        params[4].ParameterType = D3D12_ROOT_PARAMETER_TYPE_32BIT_CONSTANTS;
        params[4].Constants = {0,0,sizeof(WarpTransform)/4};
        params[4].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;
        D3D12_STATIC_SAMPLER_DESC sampler{};
        sampler.Filter = D3D12_FILTER_MIN_MAG_LINEAR_MIP_POINT;
        sampler.AddressU = sampler.AddressV = sampler.AddressW = D3D12_TEXTURE_ADDRESS_MODE_CLAMP;
        sampler.ComparisonFunc = D3D12_COMPARISON_FUNC_ALWAYS;
        sampler.ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;
        D3D12_ROOT_SIGNATURE_DESC root{5,params,1,&sampler,D3D12_ROOT_SIGNATURE_FLAG_NONE};
        ComPtr<ID3DBlob> binary, vs, ps, realPS, maskPS;
        if (FAILED(D3D12SerializeRootSignature(&root,D3D_ROOT_SIGNATURE_VERSION_1,&binary,nullptr)) ||
            FAILED(device->CreateRootSignature(0,binary->GetBufferPointer(),binary->GetBufferSize(),IID_PPV_ARGS(&root_))) ||
            FAILED(compile("vs","vs_5_0",&vs)) || FAILED(compile("ps","ps_5_0",&ps)) || FAILED(compile("realPS","ps_5_0",&realPS)) ||
            FAILED(compile("maskPS","ps_5_0",&maskPS))) return false;
        D3D12_GRAPHICS_PIPELINE_STATE_DESC pipeline{};
        pipeline.pRootSignature = root_.Get();
        pipeline.VS = {vs->GetBufferPointer(),vs->GetBufferSize()};
        pipeline.PS = {ps->GetBufferPointer(),ps->GetBufferSize()};
        pipeline.SampleMask = UINT_MAX;
        pipeline.RasterizerState.FillMode = D3D12_FILL_MODE_SOLID;
        pipeline.RasterizerState.CullMode = D3D12_CULL_MODE_NONE;
        pipeline.RasterizerState.DepthClipEnable = TRUE;
        pipeline.BlendState.RenderTarget[0].RenderTargetWriteMask = D3D12_COLOR_WRITE_ENABLE_ALL;
        pipeline.PrimitiveTopologyType = D3D12_PRIMITIVE_TOPOLOGY_TYPE_TRIANGLE;
        pipeline.NumRenderTargets = 1;
        pipeline.RTVFormats[0] = desc.Format;
        pipeline.SampleDesc.Count = 1;
        D3D12_DESCRIPTOR_HEAP_DESC heap{D3D12_DESCRIPTOR_HEAP_TYPE_CBV_SRV_UAV,count+3*SnapshotCount,
                                        D3D12_DESCRIPTOR_HEAP_FLAG_SHADER_VISIBLE,0};
        if (FAILED(device->CreateGraphicsPipelineState(&pipeline,IID_PPV_ARGS(&state_))) ||
            FAILED(device->CreateDescriptorHeap(&heap,IID_PPV_ARGS(&views_)))) return false;
        stride_ = device->GetDescriptorHandleIncrementSize(heap.Type);
        pipeline.PS = {realPS->GetBufferPointer(),realPS->GetBufferSize()};
        if (FAILED(device->CreateGraphicsPipelineState(&pipeline,IID_PPV_ARGS(&realState_)))) return false;
        pipeline.PS = {maskPS->GetBufferPointer(),maskPS->GetBufferSize()};
        pipeline.RTVFormats[0] = DXGI_FORMAT_R8_UNORM;
        if (FAILED(device->CreateGraphicsPipelineState(&pipeline,IID_PPV_ARGS(&maskState_)))) return false;
        maskBase_ = UINT(buffers.size());
        heap = {D3D12_DESCRIPTOR_HEAP_TYPE_RTV,maskBase_+SnapshotCount,D3D12_DESCRIPTOR_HEAP_FLAG_NONE,0};
        if (FAILED(device->CreateDescriptorHeap(&heap,IID_PPV_ARGS(&targets_)))) return false;
        targetStride_ = device->GetDescriptorHandleIncrementSize(heap.Type);
        auto target = targets_->GetCPUDescriptorHandleForHeapStart();
        for (auto& buffer : buffers) {
            device->CreateRenderTargetView(buffer.Get(),nullptr,target);
            target.ptr += targetStride_;
        }
        auto handle = views_->GetCPUDescriptorHandleForHeapStart();
        for (UINT i=0;i<count;i++) {
            device->CreateShaderResourceView(images[i].texture.Get(),nullptr,handle);
            handle.ptr += stride_;
        }
        auto padded = desc;
        padded.Width += 2*padX;
        padded.Height += 2*padY;
        padded.Flags = D3D12_RESOURCE_FLAG_NONE;
        desc.Flags = D3D12_RESOURCE_FLAG_NONE;
        D3D12_HEAP_PROPERTIES memory{D3D12_HEAP_TYPE_DEFAULT};
        memory.CreationNodeMask = memory.VisibleNodeMask = 1;
        for (auto& pair : snapshots_) for (unsigned i=0;i<2;++i) {
            auto& snapshot = pair[i];
            if (FAILED(device->CreateCommittedResource(&memory,D3D12_HEAP_FLAG_NONE,i ? &padded : &desc,
                    D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE,nullptr,IID_PPV_ARGS(&snapshot)))) return false;
            device->CreateShaderResourceView(snapshot.Get(),nullptr,handle);
            handle.ptr += stride_;
        }
        desc.Format = DXGI_FORMAT_R8_UNORM;
        desc.Flags = D3D12_RESOURCE_FLAG_ALLOW_RENDER_TARGET;
        for (auto& mask : masks_) {
            if (FAILED(device->CreateCommittedResource(&memory,D3D12_HEAP_FLAG_NONE,&desc,
                    D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE,nullptr,IID_PPV_ARGS(&mask)))) return false;
            device->CreateShaderResourceView(mask.Get(),nullptr,handle);
            device->CreateRenderTargetView(mask.Get(),nullptr,target);
            target.ptr += targetStride_;
            handle.ptr += stride_;
        }
        return true;
    }
    ID3D12Resource* mask(UINT group) { return masks_[group].Get(); }
    ID3D12Resource* snapshot(UINT group, UINT plane) { return snapshots_[group][plane].Get(); }
    void draw(ID3D12GraphicsCommandList* cmd, UINT image, UINT buffer, UINT group, UINT history,
              const WarpTransform& rotation, const D3D12_RESOURCE_DESC& desc, bool buildMask = false) {
        D3D12_VIEWPORT viewport{0,0,float(desc.Width),float(desc.Height),0,1};
        D3D12_RECT rect{0,0,LONG(desc.Width),LONG(desc.Height)};
        auto target = targets_->GetCPUDescriptorHandleForHeapStart();
        target.ptr += (buildMask ? maskBase_ + group : buffer) * targetStride_;
        ID3D12DescriptorHeap* heaps[]{views_.Get()};
        cmd->SetDescriptorHeaps(1,heaps);
        cmd->SetGraphicsRootSignature(root_.Get());
        cmd->SetPipelineState(buildMask ? maskState_.Get() : rotation.real ? realState_.Get() : state_.Get());
        cmd->SetGraphicsRootDescriptorTable(0,view(image));
        cmd->SetGraphicsRootDescriptorTable(1,view(images_ + 2*group));
        cmd->SetGraphicsRootDescriptorTable(2,view(images_ + 2*history + 1));
        if (!buildMask) cmd->SetGraphicsRootDescriptorTable(3,view(images_ + 2*SnapshotCount + group));
        cmd->SetGraphicsRoot32BitConstants(4,sizeof(rotation)/4,&rotation,0);
        cmd->OMSetRenderTargets(1,&target,FALSE,nullptr);
        cmd->RSSetViewports(1,&viewport);
        cmd->RSSetScissorRects(1,&rect);
        cmd->IASetPrimitiveTopology(D3D_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
        cmd->DrawInstanced(3,1,0,0);
    }
};
}
