#pragma once

enum CmiNrdDenoiser {
    CmiNrdReblurBoth, CmiNrdRelaxBoth, CmiNrdSigma,
    CmiNrdReblurDiffuse, CmiNrdRelaxDiffuse, CmiNrdReblurSpecular, CmiNrdRelaxSpecular, CmiNrdCount
};

#include <d3d12.h>
#include <wrl/client.h>
#include <NRD.h>
#include <array>
#include <vector>

/** Records the SDK's DXIL dispatches directly on the queue used by the GL interop session. */
class IterationRpNrd {
public:
    struct Texture {
        Microsoft::WRL::ComPtr<ID3D12Resource> resource;
        D3D12_RESOURCE_STATES state;
    };
    using Resources = std::array<Texture, static_cast<size_t>(nrd::ResourceType::MAX_NUM)>;

    ~IterationRpNrd();
    void initialize(ID3D12Device* device, unsigned width, unsigned height, int algorithm);
    void record(ID3D12GraphicsCommandList* commands, unsigned slot, Resources& textures,
                const float* matrices, float jitterX, float jitterY, float elapsed, bool reset);

private:
    struct Slot {
        Microsoft::WRL::ComPtr<ID3D12DescriptorHeap> descriptors;
        Microsoft::WRL::ComPtr<ID3D12Resource> constants;
        unsigned char* mapped = nullptr;
    };
    ID3D12Device* device = nullptr;
    nrd::Instance* instance = nullptr;
    const nrd::InstanceDesc* description = nullptr;
    nrd::CommonSettings settings;
    bool started = false;
    bool rejected = false;
    nrd::Identifier id = 1;
    Microsoft::WRL::ComPtr<ID3D12RootSignature> root;
    std::vector<Microsoft::WRL::ComPtr<ID3D12PipelineState>> shaders;
    std::vector<Texture> permanent, transient;
    std::array<Slot, 3> slots;
    unsigned step = 0, srvCount = 0, uavCount = 0, constantBytes = 0;

    void initializeBindings();
    void allocateTextures(const nrd::TextureDesc* pool, unsigned count, std::vector<Texture>& destination);
    Texture& texture(const nrd::ResourceDesc& resource, Resources& textures);
};
