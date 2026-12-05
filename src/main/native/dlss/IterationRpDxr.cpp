#include <windows.h>
#include <d3d12.h>
#include <dxgi1_6.h>
#include <wrl/client.h>
#include <jni.h>
#include <algorithm>
#include <array>
#include <cmath>
#include <cstring>
#include <map>
#include <memory>
#include <stdexcept>
#include <vector>
#ifdef CMI_NVAPI
#include <nvapi.h>
#endif
#include "IterationRpTraceShader.h"

namespace {
using Microsoft::WRL::ComPtr;
using Resource = ComPtr<ID3D12Resource>;

void check(HRESULT result, const char* operation) {
    if (FAILED(result)) throw std::runtime_error(operation);
}

ComPtr<IDXGIAdapter1> adapter(jlong bits) {
    LUID id{};
    std::memcpy(&id, &bits, sizeof(id));
    ComPtr<IDXGIFactory4> factory;
    check(CreateDXGIFactory1(IID_PPV_ARGS(&factory)), "Opening DXGI for IterationRP");
    ComPtr<IDXGIAdapter1> selected;
    check(factory->EnumAdapterByLuid(id, IID_PPV_ARGS(&selected)), "Finding the OpenGL adapter for IterationRP");
    DXGI_ADAPTER_DESC1 info{};
    check(selected->GetDesc1(&info), "Reading the IterationRP adapter");
    if (info.VendorId != 0x10de || (info.Flags & DXGI_ADAPTER_FLAG_SOFTWARE))
        throw std::runtime_error("IterationRP RTX requires a hardware NVIDIA adapter");
    return selected;
}

struct Segment { float origin[3], minimum, direction[3], maximum; };
struct Hit { float distance; UINT instance, primitive, frontFace; };
struct Node {
    jlong revision = -1;
    UINT vertices = 0;
    bool dirty = false;
    UINT64 compactBytes = 0;
    UINT64 allocationBytes = 0;
    std::array<float, 12> transform{};
    Resource mesh, blas;
};

constexpr size_t LIVE_SLOTS = 3;
struct SharedSlot {
    UINT count = 0;
    UINT64 sequence = 0;
    UINT64 token = 0;
    Resource rays, hits;
    ComPtr<ID3D12Fence> published, evaluated;
    ComPtr<ID3D12CommandAllocator> allocator;
    std::vector<Resource> retained;
};

class Dxr {
    ComPtr<IDXGIAdapter1> selected;
    ComPtr<ID3D12Device5> device;
    ComPtr<ID3D12CommandQueue> queue;
    ComPtr<ID3D12CommandAllocator> allocator;
    ComPtr<ID3D12GraphicsCommandList4> commands;
    ComPtr<ID3D12Fence> fence;
    ComPtr<ID3D12RootSignature> root;
    ComPtr<ID3D12PipelineState> compute;
    ComPtr<ID3D12CommandSignature> indirectDispatch;
    ComPtr<ID3D12QueryHeap> timestamps;
    std::map<UINT, Node> chunks;
    std::vector<Resource> scratch;
    std::array<SharedSlot, LIVE_SLOTS> shared;
    Resource tlas;
    Resource buildScratch;
    UINT tlasCount = 0;
    bool tlasDirty = true;
    bool submitted = false;
    bool compactBlas = false;
    UINT64 sequence = 0, frequency = 0;
    HANDLE event = nullptr;

    Resource buffer(UINT64 bytes, D3D12_HEAP_TYPE heap, D3D12_RESOURCE_STATES state,
                    D3D12_RESOURCE_FLAGS flags = D3D12_RESOURCE_FLAG_NONE,
                    D3D12_HEAP_FLAGS heapFlags = D3D12_HEAP_FLAG_NONE) {
        D3D12_HEAP_PROPERTIES memory{};
        memory.Type = heap;
        memory.CreationNodeMask = memory.VisibleNodeMask = 1;
        D3D12_RESOURCE_DESC desc{};
        desc.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
        desc.Width = bytes;
        desc.Height = desc.DepthOrArraySize = desc.MipLevels = desc.SampleDesc.Count = 1;
        desc.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;
        desc.Flags = flags;
        Resource result;
        check(device->CreateCommittedResource(&memory, heapFlags, &desc, state, nullptr, IID_PPV_ARGS(&result)),
              "Allocating IterationRP DXR buffer");
        return result;
    }

    Resource upload(const void* data, size_t size) {
        Resource result = buffer(size, D3D12_HEAP_TYPE_UPLOAD, D3D12_RESOURCE_STATE_GENERIC_READ);
        D3D12_RANGE none{0, 0};
        void* mapped = nullptr;
        check(result->Map(0, &none, &mapped), "Mapping IterationRP DXR upload");
        std::memcpy(mapped, data, size);
        result->Unmap(0, nullptr);
        return result;
    }

    void order(ID3D12Resource* resource) {
        D3D12_RESOURCE_BARRIER barrier{};
        barrier.Type = D3D12_RESOURCE_BARRIER_TYPE_UAV;
        barrier.UAV.pResource = resource;
        commands->ResourceBarrier(1, &barrier);
    }

    void build(Resource& acceleration, D3D12_BUILD_RAYTRACING_ACCELERATION_STRUCTURE_INPUTS input, bool update,
               D3D12_GPU_VIRTUAL_ADDRESS compactSize = 0) {
        D3D12_RAYTRACING_ACCELERATION_STRUCTURE_PREBUILD_INFO size{};
        device->GetRaytracingAccelerationStructurePrebuildInfo(&input, &size);
        if (!size.ResultDataMaxSizeInBytes) throw std::runtime_error("Invalid IterationRP DXR acceleration structure");
        if (update) input.Flags |= D3D12_RAYTRACING_ACCELERATION_STRUCTURE_BUILD_FLAG_PERFORM_UPDATE;
        else {
            if (acceleration) scratch.push_back(std::move(acceleration));
            acceleration = buffer(size.ResultDataMaxSizeInBytes, D3D12_HEAP_TYPE_DEFAULT,
                    D3D12_RESOURCE_STATE_RAYTRACING_ACCELERATION_STRUCTURE, D3D12_RESOURCE_FLAG_ALLOW_UNORDERED_ACCESS);
        }
        UINT64 scratchBytes = update ? size.UpdateScratchDataSizeInBytes : size.ScratchDataSizeInBytes;
        if (!buildScratch || buildScratch->GetDesc().Width < scratchBytes) {
            if (buildScratch) scratch.push_back(std::move(buildScratch));
            buildScratch = buffer(scratchBytes, D3D12_HEAP_TYPE_DEFAULT, D3D12_RESOURCE_STATE_UNORDERED_ACCESS,
                    D3D12_RESOURCE_FLAG_ALLOW_UNORDERED_ACCESS);
        } else order(buildScratch.Get());
        D3D12_BUILD_RAYTRACING_ACCELERATION_STRUCTURE_DESC build{};
        build.Inputs = input;
        build.DestAccelerationStructureData = acceleration->GetGPUVirtualAddress();
        build.SourceAccelerationStructureData = update ? build.DestAccelerationStructureData : 0;
        build.ScratchAccelerationStructureData = buildScratch->GetGPUVirtualAddress();
        D3D12_RAYTRACING_ACCELERATION_STRUCTURE_POSTBUILD_INFO_DESC info{
                compactSize, D3D12_RAYTRACING_ACCELERATION_STRUCTURE_POSTBUILD_INFO_COMPACTED_SIZE};
        commands->BuildRaytracingAccelerationStructure(&build, compactSize ? 1 : 0, compactSize ? &info : nullptr);
        order(acceleration.Get());
    }

    UINT64 buildScene(ID3D12Resource* sizes) {
        UINT64 queryOffset = 0, bytesSaved = 0;
        for (auto& entry : chunks) {
            Node& chunk = entry.second;
            if (!chunk.dirty && chunk.compactBytes) {
                UINT64 oldSize = chunk.blas->GetDesc().Width;
                Resource compacted = buffer(chunk.compactBytes, D3D12_HEAP_TYPE_DEFAULT,
                        D3D12_RESOURCE_STATE_RAYTRACING_ACCELERATION_STRUCTURE, D3D12_RESOURCE_FLAG_ALLOW_UNORDERED_ACCESS);
                commands->CopyRaytracingAccelerationStructure(compacted->GetGPUVirtualAddress(),
                        chunk.blas->GetGPUVirtualAddress(), D3D12_RAYTRACING_ACCELERATION_STRUCTURE_COPY_MODE_COMPACT);
                order(compacted.Get());
                scratch.push_back(std::move(chunk.blas));
                chunk.blas = std::move(compacted);
                auto description = chunk.blas->GetDesc();
                chunk.allocationBytes = device->GetResourceAllocationInfo(0, 1, &description).SizeInBytes;
                bytesSaved += oldSize - chunk.compactBytes;
                chunk.compactBytes = 0;
                tlasDirty = true;
            }
            if (!chunk.dirty) continue;
            D3D12_RAYTRACING_GEOMETRY_DESC mesh{};
            mesh.Type = D3D12_RAYTRACING_GEOMETRY_TYPE_TRIANGLES;
            mesh.Flags = D3D12_RAYTRACING_GEOMETRY_FLAG_OPAQUE;
            mesh.Triangles.VertexBuffer = {chunk.mesh->GetGPUVirtualAddress(), 3 * sizeof(float)};
            mesh.Triangles.VertexCount = chunk.vertices;
            mesh.Triangles.VertexFormat = DXGI_FORMAT_R32G32B32_FLOAT;
            D3D12_BUILD_RAYTRACING_ACCELERATION_STRUCTURE_INPUTS input{};
            input.Type = D3D12_RAYTRACING_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL;
            input.DescsLayout = D3D12_ELEMENTS_LAYOUT_ARRAY;
            input.NumDescs = 1;
            input.Flags = D3D12_RAYTRACING_ACCELERATION_STRUCTURE_BUILD_FLAG_PREFER_FAST_TRACE;
            input.pGeometryDescs = &mesh;
            D3D12_GPU_VIRTUAL_ADDRESS query = 0;
            if (sizes) {
                query = sizes->GetGPUVirtualAddress() + queryOffset;
                queryOffset += sizeof(D3D12_RAYTRACING_ACCELERATION_STRUCTURE_POSTBUILD_INFO_COMPACTED_SIZE_DESC);
                input.Flags |= D3D12_RAYTRACING_ACCELERATION_STRUCTURE_BUILD_FLAG_ALLOW_COMPACTION;
            }
            build(chunk.blas, input, false, query);
            auto description = chunk.blas->GetDesc();
            chunk.allocationBytes = device->GetResourceAllocationInfo(0, 1, &description).SizeInBytes;
            scratch.push_back(std::move(chunk.mesh));
            chunk.dirty = false;
        }
        if (!tlasDirty) return bytesSaved;
        std::vector<D3D12_RAYTRACING_INSTANCE_DESC> instances;
        instances.reserve(chunks.size());
        for (const auto& entry : chunks) {
            D3D12_RAYTRACING_INSTANCE_DESC instance{};
            std::memcpy(instance.Transform, entry.second.transform.data(), sizeof(instance.Transform));
            instance.InstanceID = entry.first;
            instance.InstanceMask = 1;
            instance.AccelerationStructure = entry.second.blas->GetGPUVirtualAddress();
            instances.push_back(instance);
        }
        D3D12_BUILD_RAYTRACING_ACCELERATION_STRUCTURE_INPUTS input{};
        input.Type = D3D12_RAYTRACING_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL;
        input.DescsLayout = D3D12_ELEMENTS_LAYOUT_ARRAY;
        input.Flags = D3D12_RAYTRACING_ACCELERATION_STRUCTURE_BUILD_FLAG_PREFER_FAST_TRACE
                | D3D12_RAYTRACING_ACCELERATION_STRUCTURE_BUILD_FLAG_ALLOW_UPDATE;
        // An empty viewport still needs a legal TLAS so that every ray is a miss.
        if (!instances.empty()) {
            scratch.push_back(upload(instances.data(), instances.size() * sizeof(instances[0])));
            input.InstanceDescs = scratch.back()->GetGPUVirtualAddress();
        }
        input.NumDescs = static_cast<UINT>(instances.size());
        build(tlas, input, tlas && tlasCount == input.NumDescs);
        tlasDirty = false;
        tlasCount = input.NumDescs;
        return bytesSaved;
    }

    void createKernel() {
        std::array<D3D12_ROOT_PARAMETER, 5> params{};
        params[0].ParameterType = params[1].ParameterType = D3D12_ROOT_PARAMETER_TYPE_SRV;
        params[0].Descriptor.ShaderRegister = 0;
        params[1].Descriptor.ShaderRegister = 1;
        params[2].ParameterType = D3D12_ROOT_PARAMETER_TYPE_UAV;
        params[3].ParameterType = D3D12_ROOT_PARAMETER_TYPE_32BIT_CONSTANTS;
        params[3].Constants.Num32BitValues = 2;
        params[4].ParameterType = D3D12_ROOT_PARAMETER_TYPE_SRV;
        params[4].Descriptor.ShaderRegister = 2;
        D3D12_ROOT_SIGNATURE_DESC signature{};
        signature.NumParameters = static_cast<UINT>(params.size());
        signature.pParameters = params.data();
        ComPtr<ID3DBlob> blob;
        check(D3D12SerializeRootSignature(&signature, D3D_ROOT_SIGNATURE_VERSION_1, &blob, nullptr),
              "Serializing IterationRP DXR root signature");
        check(device->CreateRootSignature(0, blob->GetBufferPointer(), blob->GetBufferSize(), IID_PPV_ARGS(&root)),
              "Creating IterationRP DXR root signature");
        D3D12_COMPUTE_PIPELINE_STATE_DESC pipeline{};
        pipeline.pRootSignature = root.Get();
        pipeline.CS = {IterationRpTraceShader, sizeof(IterationRpTraceShader)};
        check(device->CreateComputePipelineState(&pipeline, IID_PPV_ARGS(&compute)), "Creating IterationRP DXR ray query");
        D3D12_INDIRECT_ARGUMENT_DESC argument{};
        argument.Type = D3D12_INDIRECT_ARGUMENT_TYPE_DISPATCH;
        D3D12_COMMAND_SIGNATURE_DESC dispatch{};
        dispatch.ByteStride = sizeof(D3D12_DISPATCH_ARGUMENTS);
        dispatch.NumArgumentDescs = 1;
        dispatch.pArgumentDescs = &argument;
        check(device->CreateCommandSignature(&dispatch, nullptr, IID_PPV_ARGS(&indirectDispatch)),
              "Creating IterationRP indirect dispatch");
    }

    void wait() {
        if (!submitted) return;
        check(fence->SetEventOnCompletion(sequence, event), "Waiting for IterationRP DXR");
        if (WaitForSingleObject(event, INFINITE) != WAIT_OBJECT_0) throw std::runtime_error("IterationRP DXR fence wait failed");
        check(device->GetDeviceRemovedReason(), "IterationRP DXR device removed");
        submitted = false;
    }

public:
    void initialize(jlong luid, bool compact) {
        compactBlas = compact;
        selected = adapter(luid);
        check(D3D12CreateDevice(selected.Get(), D3D_FEATURE_LEVEL_12_0, IID_PPV_ARGS(&device)), "Creating IterationRP DXR device");
        D3D12_FEATURE_DATA_D3D12_OPTIONS5 features{};
        check(device->CheckFeatureSupport(D3D12_FEATURE_D3D12_OPTIONS5, &features, sizeof(features)), "Probing IterationRP DXR tier");
        if (features.RaytracingTier < D3D12_RAYTRACING_TIER_1_1) throw std::runtime_error("DXR 1.1 ray queries unavailable");
        D3D12_COMMAND_QUEUE_DESC queueDesc{};
        check(device->CreateCommandQueue(&queueDesc, IID_PPV_ARGS(&queue)), "Creating IterationRP DXR queue");
        check(queue->GetTimestampFrequency(&frequency), "Reading IterationRP DXR clock");
        check(device->CreateCommandAllocator(D3D12_COMMAND_LIST_TYPE_DIRECT, IID_PPV_ARGS(&allocator)), "Allocating IterationRP DXR commands");
        check(device->CreateCommandList(0, D3D12_COMMAND_LIST_TYPE_DIRECT, allocator.Get(), nullptr, IID_PPV_ARGS(&commands)),
              "Creating IterationRP DXR commands");
        check(commands->Close(), "Initializing IterationRP DXR commands");
        check(device->CreateFence(0, D3D12_FENCE_FLAG_NONE, IID_PPV_ARGS(&fence)), "Creating IterationRP DXR fence");
        D3D12_QUERY_HEAP_DESC queries{};
        queries.Type = D3D12_QUERY_HEAP_TYPE_TIMESTAMP;
        queries.Count = 3;
        check(device->CreateQueryHeap(&queries, IID_PPV_ARGS(&timestamps)), "Creating IterationRP DXR timers");
        createKernel();
        event = CreateEventW(nullptr, FALSE, FALSE, nullptr);
        if (!event) throw std::runtime_error("Creating IterationRP DXR fence event");
    }

    ~Dxr() {
        if (submitted) try { wait(); } catch (...) {}
        if (event) CloseHandle(event);
    }

    void install(UINT id, jlong revision, const std::vector<float>& vertices, const std::array<float, 12>& transform) {
        auto existing = chunks.find(id);
        if ((existing == chunks.end() || existing->second.revision != revision) && (vertices.empty() || vertices.size() % 9 != 0))
            throw std::invalid_argument("Missing IterationRP triangle data for new revision");
        auto& node = chunks[id];
        if (node.revision != revision) {
            node.mesh = upload(vertices.data(), vertices.size() * sizeof(float));
            node.vertices = static_cast<UINT>(vertices.size() / 3);
            node.revision = revision;
            node.compactBytes = 0;
            node.dirty = tlasDirty = true;
        }
        if (node.transform != transform) {
            node.transform = transform;
            tlasDirty = true;
        }
    }

    void erase(UINT id) {
        auto node = chunks.find(id);
        if (node == chunks.end()) return;
        if (node->second.blas) scratch.push_back(std::move(node->second.blas));
        chunks.erase(node);
        tlasDirty = true;
    }

    std::array<jlong, 6> exportSlot(UINT index, UINT count) {
        auto& slot = shared.at(index);
        if (compactBlas || slot.count != 0 || count == 0 || count > 64u * 65535u)
            throw std::invalid_argument("Invalid IterationRP shared DXR slot");
        slot.rays = buffer(UINT64(count) * sizeof(Segment) + 16, D3D12_HEAP_TYPE_DEFAULT, D3D12_RESOURCE_STATE_COMMON,
                D3D12_RESOURCE_FLAG_ALLOW_UNORDERED_ACCESS, D3D12_HEAP_FLAG_SHARED);
        slot.hits = buffer(UINT64(count) * sizeof(Hit), D3D12_HEAP_TYPE_DEFAULT, D3D12_RESOURCE_STATE_COMMON,
                D3D12_RESOURCE_FLAG_ALLOW_UNORDERED_ACCESS, D3D12_HEAP_FLAG_SHARED);
        check(device->CreateFence(0, D3D12_FENCE_FLAG_SHARED, IID_PPV_ARGS(&slot.published)), "Creating the DXR GL input fence");
        check(device->CreateFence(0, D3D12_FENCE_FLAG_SHARED, IID_PPV_ARGS(&slot.evaluated)), "Creating the DXR GL output fence");
        check(device->CreateCommandAllocator(D3D12_COMMAND_LIST_TYPE_DIRECT, IID_PPV_ARGS(&slot.allocator)),
                "Creating the shared IterationRP DXR allocator");
        std::array<HANDLE, 4> handles{};
        ID3D12DeviceChild* resources[]{slot.rays.Get(), slot.hits.Get(), slot.published.Get(), slot.evaluated.Get()};
        try {
            for (size_t i = 0; i < handles.size(); ++i)
                check(device->CreateSharedHandle(resources[i], nullptr, GENERIC_ALL, nullptr, &handles[i]),
                        "Exporting a shared IterationRP DXR object");
        } catch (...) {
            for (HANDLE handle : handles) if (handle) CloseHandle(handle);
            throw;
        }
        slot.count = count;
        auto rays = slot.rays->GetDesc(), hits = slot.hits->GetDesc();
        return {reinterpret_cast<jlong>(handles[0]), reinterpret_cast<jlong>(handles[1]),
                reinterpret_cast<jlong>(handles[2]), reinterpret_cast<jlong>(handles[3]),
                static_cast<jlong>(device->GetResourceAllocationInfo(0, 1, &rays).SizeInBytes),
                static_cast<jlong>(device->GetResourceAllocationInfo(0, 1, &hits).SizeInBytes)};
    }

    bool slotAvailable(UINT index) {
        auto completed = fence->GetCompletedValue();
        if (completed == UINT64_MAX) throw std::runtime_error("IterationRP DXR device was removed");
        auto& slot = shared.at(index);
        return slot.count != 0 && !chunks.empty() && slot.sequence <= completed;
    }

    void traceShared(UINT index, UINT count, UINT64 token, bool indirect) {
        auto& slot = shared.at(index);
        if (!slotAvailable(index) || count == 0 || count > slot.count || token <= slot.token)
            throw std::invalid_argument("Invalid or unavailable IterationRP shared ray batch");
        slot.retained.clear();
        check(slot.allocator->Reset(), "Resetting the shared DXR allocator");
        check(commands->Reset(slot.allocator.Get(), compute.Get()), "Recording shared IterationRP rays");
        buildScene(nullptr);
        D3D12_RESOURCE_BARRIER barriers[2]{};
        barriers[0].Type = barriers[1].Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
        barriers[0].Transition = {slot.rays.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                D3D12_RESOURCE_STATE_COMMON, D3D12_RESOURCE_STATE_NON_PIXEL_SHADER_RESOURCE};
        if (indirect) barriers[0].Transition.StateAfter |= D3D12_RESOURCE_STATE_INDIRECT_ARGUMENT;
        barriers[1].Transition = {slot.hits.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                D3D12_RESOURCE_STATE_COMMON, D3D12_RESOURCE_STATE_UNORDERED_ACCESS};
        commands->ResourceBarrier(2, barriers);
        commands->SetComputeRootSignature(root.Get());
        commands->SetComputeRootShaderResourceView(0, tlas->GetGPUVirtualAddress());
        commands->SetComputeRootShaderResourceView(1, slot.rays->GetGPUVirtualAddress());
        commands->SetComputeRootUnorderedAccessView(2, slot.hits->GetGPUVirtualAddress());
        const UINT64 header = UINT64(slot.count) * sizeof(Segment);
        commands->SetComputeRoot32BitConstant(3, count, 0);
        commands->SetComputeRoot32BitConstant(3, indirect ? 1 : 0, 1);
        commands->SetComputeRootShaderResourceView(4, slot.rays->GetGPUVirtualAddress() + (indirect ? header : 0));
        if (indirect) commands->ExecuteIndirect(indirectDispatch.Get(), 1, slot.rays.Get(), header, nullptr, 0);
        else commands->Dispatch((count + 63) / 64, 1, 1);
        for (auto& barrier : barriers) std::swap(barrier.Transition.StateBefore, barrier.Transition.StateAfter);
        commands->ResourceBarrier(2, barriers);
        check(commands->Close(), "Closing the IterationRP shared ray batch");
        check(queue->Wait(slot.published.Get(), token), "Waiting for the GL ray buffer");
        ID3D12CommandList* lists[]{commands.Get()};
        queue->ExecuteCommandLists(1, lists);
        slot.retained.swap(scratch);
        slot.token = token;
        slot.sequence = ++sequence;
        submitted = true;
        check(queue->Signal(slot.evaluated.Get(), token), "Publishing the shared DXR hit buffer");
        check(queue->Signal(fence.Get(), slot.sequence), "Tracking the shared DXR command lifetime");
    }

    auto trace(const Segment* segments, Hit* hits, UINT count) {
        for (const auto& slot : shared)
            if (slot.count != 0) throw std::logic_error("Offline ray readback cannot use a live IterationRP DXR scene");
        std::array<double, 6> report{};
        if (chunks.empty()) {
            for (UINT i = 0; i < count; ++i) hits[i] = {segments[i].maximum, ~0u, ~0u, 0};
            tlas.Reset();
            tlasCount = 0;
            return report;
        }
        const auto bytes = count * sizeof(Hit);
        auto input = upload(segments, count * sizeof(Segment));
        auto result = buffer(bytes, D3D12_HEAP_TYPE_DEFAULT, D3D12_RESOURCE_STATE_UNORDERED_ACCESS,
                D3D12_RESOURCE_FLAG_ALLOW_UNORDERED_ACCESS);
        std::vector<Node*> queries;
        if (compactBlas) for (auto& entry : chunks) if (entry.second.dirty) queries.push_back(&entry.second);
        UINT64 queryBytes = queries.size() * sizeof(D3D12_RAYTRACING_ACCELERATION_STRUCTURE_POSTBUILD_INFO_COMPACTED_SIZE_DESC);
        UINT64 queryOffset = bytes + 3 * sizeof(UINT64);
        Resource sizes;
        if (queryBytes) sizes = buffer(queryBytes, D3D12_HEAP_TYPE_DEFAULT, D3D12_RESOURCE_STATE_UNORDERED_ACCESS,
                D3D12_RESOURCE_FLAG_ALLOW_UNORDERED_ACCESS);
        auto readback = buffer(queryOffset + queryBytes, D3D12_HEAP_TYPE_READBACK, D3D12_RESOURCE_STATE_COPY_DEST);
        check(allocator->Reset(), "Resetting IterationRP DXR allocator");
        check(commands->Reset(allocator.Get(), compute.Get()), "Recording the IterationRP ray batch");
        commands->EndQuery(timestamps.Get(), D3D12_QUERY_TYPE_TIMESTAMP, 0);
        report[3] = static_cast<double>(buildScene(sizes.Get()));
        commands->EndQuery(timestamps.Get(), D3D12_QUERY_TYPE_TIMESTAMP, 1);
        commands->SetComputeRootSignature(root.Get());
        commands->SetComputeRootShaderResourceView(0, tlas->GetGPUVirtualAddress());
        commands->SetComputeRootShaderResourceView(1, input->GetGPUVirtualAddress());
        commands->SetComputeRootUnorderedAccessView(2, result->GetGPUVirtualAddress());
        commands->SetComputeRoot32BitConstant(3, count, 0);
        commands->SetComputeRoot32BitConstant(3, 0, 1);
        commands->SetComputeRootShaderResourceView(4, input->GetGPUVirtualAddress());
        commands->Dispatch((count + 63) / 64, 1, 1);
        commands->EndQuery(timestamps.Get(), D3D12_QUERY_TYPE_TIMESTAMP, 2);
        D3D12_RESOURCE_BARRIER copy{};
        copy.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
        copy.Transition = {result.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                D3D12_RESOURCE_STATE_UNORDERED_ACCESS, D3D12_RESOURCE_STATE_COPY_SOURCE};
        commands->ResourceBarrier(1, &copy);
        commands->CopyBufferRegion(readback.Get(), 0, result.Get(), 0, bytes);
        commands->ResolveQueryData(timestamps.Get(), D3D12_QUERY_TYPE_TIMESTAMP, 0, 3, readback.Get(), bytes);
        if (sizes) {
            copy.Transition.pResource = sizes.Get();
            commands->ResourceBarrier(1, &copy);
            commands->CopyBufferRegion(readback.Get(), queryOffset, sizes.Get(), 0, queryBytes);
        }
        check(commands->Close(), "Closing IterationRp DXR batch");
        ID3D12CommandList* lists[]{commands.Get()};
        queue->ExecuteCommandLists(1, lists);
        check(queue->Signal(fence.Get(), ++sequence), "Submitting the IterationRP DXR batch");
        submitted = true;
        wait();
        D3D12_RANGE range{0, queryOffset + queryBytes};
        void* data = nullptr;
        check(readback->Map(0, &range, &data), "Reading IterationRP DXR hits");
        std::memcpy(hits, data, bytes);
        std::array<UINT64, 3> time{};
        std::memcpy(time.data(), static_cast<const char*>(data) + bytes, sizeof(time));
        for (size_t i = 0; i < queries.size(); ++i) {
            D3D12_RAYTRACING_ACCELERATION_STRUCTURE_POSTBUILD_INFO_COMPACTED_SIZE_DESC size{};
            std::memcpy(&size, static_cast<const char*>(data) + queryOffset + i * sizeof(size), sizeof(size));
            auto& node = *queries[i];
            UINT64 compacted = size.CompactedSizeInBytes;
            if (compacted && compacted < node.blas->GetDesc().Width) node.compactBytes = compacted;
        }
        D3D12_RANGE empty{0, 0};
        readback->Unmap(0, &empty);
        report[0] = (time[1] - time[0]) * 1000.0 / frequency;
        report[1] = (time[2] - time[1]) * 1000.0 / frequency;
        ComPtr<IDXGIAdapter3> memory;
        DXGI_QUERY_VIDEO_MEMORY_INFO usage{};
        if (SUCCEEDED(selected.As(&memory)) && SUCCEEDED(memory->QueryVideoMemoryInfo(0, DXGI_MEMORY_SEGMENT_GROUP_LOCAL, &usage)))
            report[2] = static_cast<double>(usage.CurrentUsage);
        for (auto& entry : chunks) {
            report[4] += static_cast<double>(entry.second.blas->GetDesc().Width);
            report[5] += static_cast<double>(entry.second.allocationBytes);
        }
        scratch.clear();
        return report;
    }
};

void error(JNIEnv* env, const std::exception& failure) {
    if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), failure.what());
}
}

#define JAVA(method) Java_com_iridium126_createmanaindustry_client_dlss_IterationRpDxr_##method
extern "C" {
JNIEXPORT jint JNICALL JAVA(capabilities)(JNIEnv* env, jclass, jlong luid) {
    try {
        auto selected = adapter(luid);
        ComPtr<ID3D12Device> device;
        check(D3D12CreateDevice(selected.Get(), D3D_FEATURE_LEVEL_12_0, IID_PPV_ARGS(&device)), "Opening RTX capability probe");
        D3D12_FEATURE_DATA_D3D12_OPTIONS5 options{};
        check(device->CheckFeatureSupport(D3D12_FEATURE_D3D12_OPTIONS5, &options, sizeof(options)), "Reading DXR capability");
        jint caps = options.RaytracingTier;
#ifdef CMI_NVAPI
        if (NvAPI_Initialize() == NVAPI_OK) {
            constexpr NVAPI_D3D12_RAYTRACING_CAPS_TYPE kinds[] = {NVAPI_D3D12_RAYTRACING_CAPS_TYPE_THREAD_REORDERING,
                    NVAPI_D3D12_RAYTRACING_CAPS_TYPE_OPACITY_MICROMAP, NVAPI_D3D12_RAYTRACING_CAPS_TYPE_CLUSTER_OPERATIONS};
            for (unsigned i = 0; i < std::size(kinds); ++i) {
                NvU32 features = 0;
                if (NvAPI_D3D12_GetRaytracingCaps(device.Get(), kinds[i], &features, sizeof(features)) == NVAPI_OK) {
                    caps |= 1 << (16 + i);
                    if (features) caps |= 1 << (8 + i);
                }
            }
            NvAPI_Unload();
        }
#endif
        return caps;
    } catch (const std::exception& failure) { error(env, failure); return 0; }
}

JNIEXPORT jlong JNICALL JAVA(open)(JNIEnv* env, jclass, jlong luid, jboolean compact) {
    try {
        auto result = std::make_unique<Dxr>();
        result->initialize(luid, compact);
        return reinterpret_cast<jlong>(result.release());
    } catch (const std::exception& failure) { error(env, failure); return 0; }
}

JNIEXPORT void JNICALL JAVA(close)(JNIEnv*, jclass, jlong value) { delete reinterpret_cast<Dxr*>(value); }

JNIEXPORT void JNICALL JAVA(update)(JNIEnv* env, jclass, jlong value, jint id, jlong revision,
        jfloatArray data, jfloatArray matrix) {
    try {
        if (!value || id < 0 || id >= (1 << 24) || revision < 0 || !data || !matrix || env->GetArrayLength(matrix) != 12)
            throw std::invalid_argument("Invalid IterationRP DXR instance");
        auto count = env->GetArrayLength(data);
        if (count > 9 * 1024 * 1024) throw std::invalid_argument("IterationRP DXR chunk triangle limit exceeded");
        std::array<float, 12> transform{};
        std::vector<float> vertices(count);
        env->GetFloatArrayRegion(matrix, 0, 12, transform.data());
        if (count) env->GetFloatArrayRegion(data, 0, count, vertices.data());
        if (env->ExceptionCheck()) return;
        auto invalid = [](float number) { return !std::isfinite(number); };
        if (std::any_of(vertices.begin(), vertices.end(), invalid) || std::any_of(transform.begin(), transform.end(), invalid))
            throw std::invalid_argument("Invalid coordinates in IterationRP DXR scene");
        reinterpret_cast<Dxr*>(value)->install(id, revision, vertices, transform);
    } catch (const std::exception& failure) { error(env, failure); }
}

JNIEXPORT void JNICALL JAVA(remove)(JNIEnv*, jclass, jlong value, jint id) {
    if (value) reinterpret_cast<Dxr*>(value)->erase(id);
}

JNIEXPORT void JNICALL JAVA(exportRaySlot)(JNIEnv* env, jclass, jlong value, jint index, jint count, jlongArray data) {
    try {
        if (!value || index < 0 || index >= LIVE_SLOTS || count <= 0 || !data || env->GetArrayLength(data) != 6)
            throw std::invalid_argument("Invalid IterationRP DXR export arguments");
        auto handles = reinterpret_cast<Dxr*>(value)->exportSlot(index, count);
        env->SetLongArrayRegion(data, 0, static_cast<jsize>(handles.size()), handles.data());
        if (env->ExceptionCheck())
            for (size_t i = 0; i < 4; ++i) CloseHandle(reinterpret_cast<HANDLE>(handles[i]));
    } catch (const std::exception& failure) { error(env, failure); }
}

JNIEXPORT jboolean JNICALL JAVA(sharedRaysAvailable)(JNIEnv* env, jclass, jlong value, jint index) {
    try {
        if (!value || index < 0 || index >= LIVE_SLOTS) return false;
        return reinterpret_cast<Dxr*>(value)->slotAvailable(index);
    } catch (const std::exception& failure) { error(env, failure); return false; }
}

JNIEXPORT void JNICALL JAVA(traceSharedRays)(JNIEnv* env, jclass, jlong value, jint index, jint count, jlong token, jboolean indirect) {
    try {
        if (!value || index < 0 || index >= LIVE_SLOTS || count <= 0 || token <= 0)
            throw std::invalid_argument("Invalid IterationRP DXR submission arguments");
        reinterpret_cast<Dxr*>(value)->traceShared(index, count, token, indirect);
    } catch (const std::exception& failure) { error(env, failure); }
}

JNIEXPORT void JNICALL JAVA(trace)(JNIEnv* env, jclass, jlong value, jobject input, jobject output,
        jint count, jdoubleArray metrics) {
    try {
        if (!value || count <= 0 || count > 64 * 65535 || !metrics || env->GetArrayLength(metrics) != 6
                || env->GetDirectBufferCapacity(input) < jlong(count) * sizeof(Segment)
                || env->GetDirectBufferCapacity(output) < jlong(count) * sizeof(Hit))
            throw std::invalid_argument("Invalid IterationRP DXR ray buffers");
        const auto* rays = static_cast<const Segment*>(env->GetDirectBufferAddress(input));
        auto* hits = static_cast<Hit*>(env->GetDirectBufferAddress(output));
        if (!rays || !hits) throw std::invalid_argument("IterationRP DXR requires direct ray buffers");
        auto stats = reinterpret_cast<Dxr*>(value)->trace(rays, hits, count);
        env->SetDoubleArrayRegion(metrics, 0, static_cast<jsize>(stats.size()), stats.data());
    } catch (const std::exception& failure) { error(env, failure); }
}
}
