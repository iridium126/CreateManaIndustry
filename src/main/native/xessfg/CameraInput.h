#pragma once
#include "CameraTimeline.h"
#include <windows.h>
#include <GameInput.h>
#include <wrl/client.h>

namespace cmi::xessfg::pacing {
// Read-only Windows GameInput snapshots. Do not replace GLFW's WM_INPUT target.
class CameraInput {
    HMODULE module_ = nullptr;
    Microsoft::WRL::ComPtr<IGameInput> input_;
public:
    ~CameraInput() {
        input_.Reset();
        if (module_) FreeLibrary(module_);
    }
    bool open() {
        module_ = LoadLibraryExW(L"gameinput.dll", nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32);
        if (!module_) return false;
        auto create = reinterpret_cast<decltype(&GameInputCreate)>(GetProcAddress(module_, "GameInputCreate"));
        return create && SUCCEEDED(create(&input_));
    }
    MousePoint read(int64_t frequency) const {
        Microsoft::WRL::ComPtr<IGameInputReading> reading;
        GameInputMouseState mouse{};
        if (!input_ || FAILED(input_->GetCurrentReading(GameInputKindMouse, nullptr, &reading)) ||
            !reading->GetMouseState(&mouse)) return {};
        const auto timestamp = reading->GetTimestamp();
        const auto now = input_->GetCurrentTimestamp();
        LARGE_INTEGER qpc{};
        QueryPerformanceCounter(&qpc);
        // GameInput timestamps use microseconds. Never turn stale reports into new input.
        const auto event = timestamp && now >= timestamp && now - timestamp < 1000000
            ? qpc.QuadPart - int64_t(now - timestamp) * frequency / 1000000 : 0;
        return {mouse.positionX, mouse.positionY, event, qpc.QuadPart};
    }
};
}
