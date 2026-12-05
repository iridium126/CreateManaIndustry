#include "IterationRpNrd.h"
#include <array>
#include <cstring>
#include <stdexcept>

using Microsoft::WRL::ComPtr;

namespace {
void check(HRESULT result, const char* message) {
    if (FAILED(result)) throw std::runtime_error(message);
}

void check(nrd::Result result, const char* message) {
    if (result != nrd::Result::SUCCESS) throw std::runtime_error(message);
}

DXGI_FORMAT format(nrd::Format value) {
    constexpr DXGI_FORMAT dxgi[] = {
        DXGI_FORMAT_R8_UNORM, DXGI_FORMAT_R8_SNORM, DXGI_FORMAT_R8_UINT, DXGI_FORMAT_R8_SINT,
        DXGI_FORMAT_R8G8_UNORM, DXGI_FORMAT_R8G8_SNORM, DXGI_FORMAT_R8G8_UINT, DXGI_FORMAT_R8G8_SINT,
        DXGI_FORMAT_R8G8B8A8_UNORM, DXGI_FORMAT_R8G8B8A8_SNORM, DXGI_FORMAT_R8G8B8A8_UINT, DXGI_FORMAT_R8G8B8A8_SINT,
        DXGI_FORMAT_R8G8B8A8_UNORM_SRGB,
        DXGI_FORMAT_R16_UNORM, DXGI_FORMAT_R16_SNORM, DXGI_FORMAT_R16_UINT, DXGI_FORMAT_R16_SINT, DXGI_FORMAT_R16_FLOAT,
        DXGI_FORMAT_R16G16_UNORM, DXGI_FORMAT_R16G16_SNORM, DXGI_FORMAT_R16G16_UINT, DXGI_FORMAT_R16G16_SINT, DXGI_FORMAT_R16G16_FLOAT,
        DXGI_FORMAT_R16G16B16A16_UNORM, DXGI_FORMAT_R16G16B16A16_SNORM, DXGI_FORMAT_R16G16B16A16_UINT,
        DXGI_FORMAT_R16G16B16A16_SINT, DXGI_FORMAT_R16G16B16A16_FLOAT,
        DXGI_FORMAT_R32_UINT, DXGI_FORMAT_R32_SINT, DXGI_FORMAT_R32_FLOAT,
        DXGI_FORMAT_R32G32_UINT, DXGI_FORMAT_R32G32_SINT, DXGI_FORMAT_R32G32_FLOAT,
        DXGI_FORMAT_R32G32B32_UINT, DXGI_FORMAT_R32G32B32_SINT, DXGI_FORMAT_R32G32B32_FLOAT,
        DXGI_FORMAT_R32G32B32A32_UINT, DXGI_FORMAT_R32G32B32A32_SINT, DXGI_FORMAT_R32G32B32A32_FLOAT,
        DXGI_FORMAT_R10G10B10A2_UNORM, DXGI_FORMAT_R10G10B10A2_UINT, DXGI_FORMAT_R11G11B10_FLOAT, DXGI_FORMAT_R9G9B9E5_SHAREDEXP
    };
    static_assert(std::size(dxgi) == static_cast<size_t>(nrd::Format::MAX_NUM));
    return dxgi[static_cast<size_t>(value)];
}

D3D12_HEAP_PROPERTIES heap(D3D12_HEAP_TYPE type) {
    D3D12_HEAP_PROPERTIES result{};
    result.Type = type;
    result.CreationNodeMask = result.VisibleNodeMask = 1;
    return result;
}

void moveTo(ID3D12GraphicsCommandList* commands, IterationRpNrd::Texture& texture, D3D12_RESOURCE_STATES state) {
    D3D12_RESOURCE_BARRIER barrier{};
    if (state != texture.state) {
        barrier.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
        barrier.Transition = {texture.resource.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES, texture.state, state};
        texture.state = state;
    } else if (state == D3D12_RESOURCE_STATE_UNORDERED_ACCESS) {
        barrier.Type = D3D12_RESOURCE_BARRIER_TYPE_UAV;
        barrier.UAV.pResource = texture.resource.Get();
    } else return;
    commands->ResourceBarrier(1, &barrier);
}
}

IterationRpNrd::~IterationRpNrd() {
    for (auto& slot : slots) if (slot.mapped) slot.constants->Unmap(0, nullptr);
    if (instance) nrd::DestroyInstance(*instance);
}

void IterationRpNrd::initialize(ID3D12Device* gpu, unsigned width, unsigned height, int algorithm) {
    constexpr nrd::Denoiser algorithms[CmiNrdCount]{nrd::Denoiser::REBLUR_DIFFUSE_SPECULAR,
        nrd::Denoiser::RELAX_DIFFUSE_SPECULAR, nrd::Denoiser::SIGMA_SHADOW,
        nrd::Denoiser::REBLUR_DIFFUSE, nrd::Denoiser::RELAX_DIFFUSE,
        nrd::Denoiser::REBLUR_SPECULAR, nrd::Denoiser::RELAX_SPECULAR};
    if (algorithm < 0 || algorithm >= std::size(algorithms)) throw std::invalid_argument("Unknown NRD algorithm");
    const auto* library = nrd::GetLibraryDesc();
    if (library->normalEncoding != nrd::NormalEncoding::R10_G10_B10_A2_UNORM
            || library->roughnessEncoding != nrd::RoughnessEncoding::LINEAR)
        throw std::runtime_error("The NRD shader guide encoding differs from the GL interop format");
    device = gpu;
    const nrd::DenoiserDesc method{id, algorithms[algorithm]};
    nrd::InstanceCreationDesc create{};
    create.denoisers = &method;
    create.denoisersNum = 1;
    check(nrd::CreateInstance(create, instance), "Creating NRD instance");
    description = nrd::GetInstanceDesc(*instance);
    if (algorithm == CmiNrdSigma) {
        nrd::SigmaSettings sigma{};
        sigma.maxStabilizedFrameNum = 0;
        check(nrd::SetDenoiserSettings(*instance, id, &sigma), "Configuring NRD SIGMA");
    }
    settings.resourceSize[0] = settings.resourceSizePrev[0] = settings.rectSize[0] = settings.rectSizePrev[0] = uint16_t(width);
    settings.resourceSize[1] = settings.resourceSizePrev[1] = settings.rectSize[1] = settings.rectSizePrev[1] = uint16_t(height);
    settings.motionVectorScale[0] = 1.0f / width;
    settings.motionVectorScale[1] = 1.0f / height;
    initializeBindings();
    allocateTextures(description->permanentPool, description->permanentPoolSize, permanent);
    allocateTextures(description->transientPool, description->transientPoolSize, transient);
}

void IterationRpNrd::initializeBindings() {
    const auto& contract = *description;
    srvCount = contract.descriptorPoolDesc.perSetTexturesMaxNum;
    uavCount = contract.descriptorPoolDesc.perSetStorageTexturesMaxNum;
    constantBytes = (contract.constantBufferMaxDataSize + 255) & ~255u;
    std::array<D3D12_DESCRIPTOR_RANGE, 2> ranges{};
    unsigned rangeCount = 0;
    auto addRange = [&](D3D12_DESCRIPTOR_RANGE_TYPE type, unsigned count, unsigned offset) {
        if (count) ranges[rangeCount++] = {type, count, contract.resourcesBaseRegisterIndex, contract.resourcesSpaceIndex, offset};
    };
    addRange(D3D12_DESCRIPTOR_RANGE_TYPE_SRV, srvCount, 0);
    addRange(D3D12_DESCRIPTOR_RANGE_TYPE_UAV, uavCount, srvCount);
    std::vector<D3D12_STATIC_SAMPLER_DESC> samplers(contract.samplersNum);
    for (unsigned i = 0; i < samplers.size(); ++i) {
        auto& sampler = samplers[i];
        sampler.Filter = contract.samplers[i] == nrd::Sampler::NEAREST_CLAMP
                ? D3D12_FILTER_MIN_MAG_MIP_POINT : D3D12_FILTER_MIN_MAG_MIP_LINEAR;
        sampler.AddressU = sampler.AddressV = sampler.AddressW = D3D12_TEXTURE_ADDRESS_MODE_CLAMP;
        sampler.MaxAnisotropy = 1;
        sampler.ComparisonFunc = D3D12_COMPARISON_FUNC_ALWAYS;
        sampler.MaxLOD = D3D12_FLOAT32_MAX;
        sampler.ShaderRegister = contract.samplersBaseRegisterIndex + i;
        sampler.RegisterSpace = contract.constantBufferAndSamplersSpaceIndex;
    }
    std::array<D3D12_ROOT_PARAMETER, 2> params{};
    params[0].ParameterType = D3D12_ROOT_PARAMETER_TYPE_DESCRIPTOR_TABLE;
    params[0].DescriptorTable = {rangeCount, ranges.data()};
    params[1].ParameterType = D3D12_ROOT_PARAMETER_TYPE_CBV;
    params[1].Descriptor = {contract.constantBufferRegisterIndex, contract.constantBufferAndSamplersSpaceIndex};
    D3D12_ROOT_SIGNATURE_DESC signature{};
    signature.NumParameters = static_cast<unsigned>(params.size());
    signature.pParameters = params.data();
    signature.NumStaticSamplers = static_cast<unsigned>(samplers.size());
    signature.pStaticSamplers = samplers.data();
    ComPtr<ID3DBlob> binary;
    check(D3D12SerializeRootSignature(&signature, D3D_ROOT_SIGNATURE_VERSION_1, &binary, nullptr), "Serializing NRD bindings");
    check(device->CreateRootSignature(0, binary->GetBufferPointer(), binary->GetBufferSize(), IID_PPV_ARGS(&root)), "Creating NRD bindings");
    shaders.resize(contract.pipelinesNum);
    for (unsigned i = 0; i < shaders.size(); ++i) {
        const auto& shader = contract.pipelines[i].computeShaderDXIL;
        if (!shader.bytecode || !shader.size) throw std::runtime_error("NRD SDK lacks embedded DXIL");
        D3D12_COMPUTE_PIPELINE_STATE_DESC pipeline{};
        pipeline.pRootSignature = root.Get();
        pipeline.CS = {shader.bytecode, shader.size};
        check(device->CreateComputePipelineState(&pipeline, IID_PPV_ARGS(&shaders[i])), "Linking an NRD D3D12 shader");
    }
    step = device->GetDescriptorHandleIncrementSize(D3D12_DESCRIPTOR_HEAP_TYPE_CBV_SRV_UAV);
    for (auto& slot : slots) {
        D3D12_DESCRIPTOR_HEAP_DESC descriptors{};
        descriptors.Type = D3D12_DESCRIPTOR_HEAP_TYPE_CBV_SRV_UAV;
        descriptors.NumDescriptors = (srvCount + uavCount) * contract.descriptorPoolDesc.setsMaxNum;
        descriptors.Flags = D3D12_DESCRIPTOR_HEAP_FLAG_SHADER_VISIBLE;
        check(device->CreateDescriptorHeap(&descriptors, IID_PPV_ARGS(&slot.descriptors)), "Allocating NRD descriptors");
        auto upload = heap(D3D12_HEAP_TYPE_UPLOAD);
        D3D12_RESOURCE_DESC buffer{};
        buffer.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
        buffer.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;
        buffer.Width = constantBytes * contract.descriptorPoolDesc.setsMaxNum;
        buffer.Height = buffer.DepthOrArraySize = buffer.MipLevels = buffer.SampleDesc.Count = 1;
        check(device->CreateCommittedResource(&upload, D3D12_HEAP_FLAG_NONE, &buffer, D3D12_RESOURCE_STATE_GENERIC_READ,
                nullptr, IID_PPV_ARGS(&slot.constants)), "Allocating NRD constants");
        D3D12_RANGE neverRead{0, 0};
        void* map = nullptr;
        check(slot.constants->Map(0, &neverRead, &map), "Mapping NRD constants");
        slot.mapped = static_cast<unsigned char*>(map);
    }
}

void IterationRpNrd::allocateTextures(const nrd::TextureDesc* pool, unsigned count, std::vector<Texture>& destination) {
    destination.resize(count);
    auto memory = heap(D3D12_HEAP_TYPE_DEFAULT);
    for (unsigned i = 0; i < count; ++i) {
        const auto& texture = pool[i];
        D3D12_RESOURCE_DESC image{};
        image.Dimension = D3D12_RESOURCE_DIMENSION_TEXTURE2D;
        image.Width = (settings.resourceSize[0] + texture.downsampleFactor - 1) / texture.downsampleFactor;
        image.Height = (settings.resourceSize[1] + texture.downsampleFactor - 1) / texture.downsampleFactor;
        image.MipLevels = image.DepthOrArraySize = image.SampleDesc.Count = 1;
        image.Format = format(texture.format);
        image.Flags = D3D12_RESOURCE_FLAG_ALLOW_UNORDERED_ACCESS;
        destination[i].state = D3D12_RESOURCE_STATE_COMMON;
        check(device->CreateCommittedResource(&memory, D3D12_HEAP_FLAG_NONE, &image, destination[i].state, nullptr,
                IID_PPV_ARGS(&destination[i].resource)), "Allocating NRD intermediate or history texture");
    }
}

auto IterationRpNrd::texture(const nrd::ResourceDesc& binding, Resources& textures) -> Texture& {
    if (binding.type == nrd::ResourceType::PERMANENT_POOL) return permanent.at(binding.indexInPool);
    if (binding.type == nrd::ResourceType::TRANSIENT_POOL) return transient.at(binding.indexInPool);
    auto& result = textures.at(static_cast<size_t>(binding.type));
    if (!result.resource) throw std::runtime_error("A required NRD input or output was not supplied");
    return result;
}

void IterationRpNrd::record(ID3D12GraphicsCommandList* commands, unsigned index, Resources& textures,
        const float* matrices, float jitterX, float jitterY, float elapsed, bool reset) {
    if (rejected) throw std::runtime_error("NRD history was invalidated by a failed submission");
    rejected = true;
    bool clear = reset || !started;
    settings.frameIndex = clear ? 0 : settings.frameIndex + 1;
    settings.timeDeltaBetweenFrames = elapsed;
    settings.accumulationMode = clear ? nrd::AccumulationMode::CLEAR_AND_RESTART : nrd::AccumulationMode::CONTINUE;
    settings.cameraJitterPrev[0] = clear ? jitterX : settings.cameraJitter[0];
    settings.cameraJitterPrev[1] = clear ? jitterY : settings.cameraJitter[1];
    settings.cameraJitter[0] = jitterX;
    settings.cameraJitter[1] = jitterY;
    std::memcpy(settings.worldToViewMatrix, matrices, 16 * sizeof(float));
    std::memcpy(settings.viewToClipMatrix, matrices + 16, 16 * sizeof(float));
    std::memcpy(settings.worldToViewMatrixPrev, matrices + (clear ? 0 : 32), 16 * sizeof(float));
    std::memcpy(settings.viewToClipMatrixPrev, matrices + (clear ? 16 : 48), 16 * sizeof(float));
    check(nrd::SetCommonSettings(*instance, settings), "Configuring NRD frame state");

    const nrd::DispatchDesc* passes = nullptr;
    uint32_t count = 0;
    check(nrd::GetComputeDispatches(*instance, &id, 1, passes, count), "Building the NRD dispatch list");
    if (!count || count > description->descriptorPoolDesc.setsMaxNum) throw std::runtime_error("Invalid NRD dispatch count");
    std::array<D3D12_RESOURCE_STATES, std::tuple_size<Resources>::value> initial{};
    for (size_t i = 0; i < textures.size(); ++i) initial[i] = textures[i].state;
    Slot& slot = slots.at(index);
    ID3D12DescriptorHeap* heaps[]{slot.descriptors.Get()};
    commands->SetDescriptorHeaps(1, heaps);
    commands->SetComputeRootSignature(root.Get());
    auto cpu = slot.descriptors->GetCPUDescriptorHandleForHeapStart();
    auto gpu = slot.descriptors->GetGPUDescriptorHandleForHeapStart();
    for (uint32_t pass = 0; pass < count; ++pass) {
        const auto& dispatch = passes[pass];
        unsigned srvs = 0, uavs = 0;
        for (uint32_t i = 0; i < dispatch.resourcesNum; ++i) {
            const auto& binding = dispatch.resources[i];
            auto& image = texture(binding, textures);
            auto* resource = image.resource.Get();
            if (binding.descriptorType == nrd::DescriptorType::TEXTURE) {
                if (srvs >= srvCount) throw std::runtime_error("NRD SRV range exceeded");
                moveTo(commands, image, D3D12_RESOURCE_STATE_NON_PIXEL_SHADER_RESOURCE);
                D3D12_SHADER_RESOURCE_VIEW_DESC view{};
                view.Format = resource->GetDesc().Format;
                view.ViewDimension = D3D12_SRV_DIMENSION_TEXTURE2D;
                view.Shader4ComponentMapping = D3D12_DEFAULT_SHADER_4_COMPONENT_MAPPING;
                view.Texture2D.MipLevels = 1;
                device->CreateShaderResourceView(resource, &view, {cpu.ptr + srvs++ * step});
            } else {
                if (uavs >= uavCount) throw std::runtime_error("NRD UAV range exceeded");
                moveTo(commands, image, D3D12_RESOURCE_STATE_UNORDERED_ACCESS);
                D3D12_UNORDERED_ACCESS_VIEW_DESC view{};
                view.Format = resource->GetDesc().Format;
                view.ViewDimension = D3D12_UAV_DIMENSION_TEXTURE2D;
                device->CreateUnorderedAccessView(resource, nullptr, &view, {cpu.ptr + (srvCount + uavs++) * step});
            }
        }
        if (dispatch.constantBufferDataSize > constantBytes) throw std::runtime_error("NRD constants exceeded slot capacity");
        unsigned offset = pass * constantBytes;
        if (dispatch.constantBufferDataSize) std::memcpy(slot.mapped + offset, dispatch.constantBufferData, dispatch.constantBufferDataSize);
        commands->SetComputeRootDescriptorTable(0, gpu);
        commands->SetComputeRootConstantBufferView(1, slot.constants->GetGPUVirtualAddress() + offset);
        commands->SetPipelineState(shaders.at(dispatch.pipelineIndex).Get());
        commands->Dispatch(dispatch.gridWidth, dispatch.gridHeight, 1);
        cpu.ptr += (srvCount + uavCount) * step;
        gpu.ptr += (srvCount + uavCount) * step;
    }
    for (size_t i = 0; i < textures.size(); ++i) if (textures[i].resource) moveTo(commands, textures[i], initial[i]);
    started = true;
    rejected = false;
}
