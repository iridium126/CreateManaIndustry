#pragma once
#include <d3d12.h>
#include <wrl/client.h>
#include <cstdint>

namespace cmi::xessfg::pacing {
using Microsoft::WRL::ComPtr;
struct TimestampProbe {
    ComPtr<ID3D12QueryHeap> heap;
    ComPtr<ID3D12Resource> readback;
    UINT64 frequency = 0;

    bool initialize(ID3D12Device* gpu, ID3D12CommandQueue* commands, D3D12_QUERY_HEAP_TYPE type, unsigned rows) {
        if (FAILED(commands->GetTimestampFrequency(&frequency)) || !frequency) return false;
        D3D12_QUERY_HEAP_DESC query{type, 2 * rows, 0};
        if (FAILED(gpu->CreateQueryHeap(&query, IID_PPV_ARGS(&heap)))) return false;
        D3D12_HEAP_PROPERTIES memory{D3D12_HEAP_TYPE_READBACK};
        memory.CreationNodeMask = memory.VisibleNodeMask = 1;
        D3D12_RESOURCE_DESC storage{};
        storage.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
        storage.Width = 2 * rows * sizeof(UINT64);
        storage.Height = storage.DepthOrArraySize = storage.MipLevels = storage.SampleDesc.Count = 1;
        storage.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;
        if (SUCCEEDED(gpu->CreateCommittedResource(&memory, D3D12_HEAP_FLAG_NONE, &storage,
                D3D12_RESOURCE_STATE_COPY_DEST, nullptr, IID_PPV_ARGS(&readback)))) return true;
        heap.Reset();
        return false;
    }

    void begin(ID3D12GraphicsCommandList* list, UINT slot) {
        list->EndQuery(heap.Get(), D3D12_QUERY_TYPE_TIMESTAMP, slot * 2);
    }

    void end(ID3D12GraphicsCommandList* list, UINT slot, bool defer = false) {
        list->EndQuery(heap.Get(), D3D12_QUERY_TYPE_TIMESTAMP, slot * 2 + 1);
        if (!defer) resolve(list, slot);
    }

    void resolve(ID3D12GraphicsCommandList* list, UINT slot) {
        list->ResolveQueryData(heap.Get(), D3D12_QUERY_TYPE_TIMESTAMP, slot * 2, 2,
                               readback.Get(), slot * 2 * sizeof(UINT64));
    }

    int64_t read(UINT slot, int64_t* endTick = nullptr, int64_t* startTick = nullptr) {
        void* mapped = nullptr;
        D3D12_RANGE range{slot * 2 * sizeof(UINT64), (slot * 2 + 2) * sizeof(UINT64)};
        if (FAILED(readback->Map(0, &range, &mapped))) return INT64_MIN;
        const auto ticks = static_cast<const UINT64*>(mapped) + slot * 2;
        if (endTick) *endTick = static_cast<int64_t>(ticks[1]);
        if (startTick) *startTick = static_cast<int64_t>(ticks[0]);
        const auto elapsed = ticks[1] >= ticks[0] ? static_cast<int64_t>((ticks[1] - ticks[0]) * 1.0e9 / frequency)
                                                : INT64_MIN;
        const D3D12_RANGE written{0, 0};
        readback->Unmap(0, &written);
        return elapsed;
    }
};

}
