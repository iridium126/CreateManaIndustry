# 安装与选择粒子引擎后端

使用 Java 21 运行 `./gradlew build`（Windows：`.\gradlew.bat build`），安装 `build/libs` 中的分发 JAR。普通构建校验并嵌入预编译模块，不需要 CUDA、OptiX 或 DXR SDK。

## 客户端配置

| 配置 | 默认及行为 |
| --- | --- |
| `allayStorm.simulationBackend` | `AUTO` 优先选择可用的 OptiX，再考虑 DXR；原生不可用或发生故障时回退 OpenGL。显式 `OPTIX`／`DXR` 不自动切至 OpenGL，故障时保留最近有效显示；`OPENGL` 直接使用 Minecraft 当前 GPU。 |
| `allayStorm.simulationGpu` | `"minecraft"` 跟随 Minecraft 渲染 GPU。也可在配置页固定设备，保存格式为 `PNP-<64 位十六进制 ID>|<可选型号>`；`OPENGL` 忽略这个选择。 |
| `allayStorm.shaderPackShadowCasting` | 布尔值，默认 `true`。仅控制 Iris 阴影阶段的 MODEL 投影。旧 `shaderPackShadowQuality` 不迁移；曾使用 `OFF` 时请手动设为 `false`。 |
| `particles.receiveShadows` | 布尔值，默认 `true`。独立控制接收阴影请求；光影包无法满足原生免接收契约时仍保留原生接收，并报告原因。 |

主视图对风暴成员和远景 LOD 仍使用同帧共享不透明深度；这不是独立 RT 遮挡，也不用于裁剪阴影投影者。详见 [MODEL 阴影](particle-shadow-quality.md)。

原生模块仅在受支持的 Windows x64 环境使用。OptiX 需要可用的 NVIDIA CUDA／OptiX 驱动；DXR 需要支持该路径和显示交接的 D3D12 设备，不要求 NVIDIA CUDA。共享条件、分卡传输和故障以 `/cmi particle profile hardware status` 的实际后端、设备、交接方式和失败原因判断。后端／设备改动在风暴身份边界应用。

## 原生维护

只有修改原生模块时才在配置了工具链的 Windows 上重建：OptiX 使用 `powershell -File scripts/particles/build_optix.ps1`；DXR 使用 `powershell -File scripts/particles/build_dxr.ps1 -Publish`。发布前检查生成布局、模块版本和哈希；重启客户端以加载新模块。性能采集见 [客户端采集](particle-engine-performance.md)。
