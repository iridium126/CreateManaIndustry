# 性能验证与客户端采集

生产入口与后端见 [粒子引擎](particle-engine-dev.md)、[安装](particle-engine-install.md)。同帧不透明深度用于风暴的主视图显示；独立 RT 相机／光源遮挡不在当前生产路径。

## 离屏工具

从仓库根目录运行。遮挡、绘制和外部 CUDA／D3D12 的整帧成本不能由离屏回放换算。

```powershell
python scripts/particles/particle_tool.py verify --gl-only
python scripts/particles/particle_tool.py verify --suite DomeGatherGpuValidation --suite StormCollisionGpuValidation --suite AllayAnimationGpuValidation
python scripts/particles/particle_tool.py replay --capture <完整命令捕获目录>
python scripts/particles/particle_tool.py bench --a <基线捕获目录> --b <候选捕获目录>
python scripts/particles/particle_tool.py topology --seconds 900 --members 65536
python scripts/particles/particle_tool.py lifecycle --capture <spatial.csv> --require-drained
python scripts/particles/particle_tool.py package
```

隐藏 GLFW／OpenGL 验证覆盖实际着色器、固定时钟、身份、接触、布局、失败退休等；实际覆盖和跳过原因以本次结果为准。回放使用记录时的 GL compute、copy、upload、clear 与 barrier 日志；活动原生模拟时不能录制可用的 GL 命令回放。拓扑实验为固定输入的查询控制，不是 Storm 完整模拟。冻结历史基线与输出目录如有保留，仅证明对应源版本和场景。

## 实机对照

用同一世界备份、相机坐标／朝向／FOV、分辨率、粒子数量、光影包及有效选项。固定电源模式、实际模拟设备；关闭限帧、VSync 和自动粒子节流。先预热，再分别采集正常飞行、Dome 集结／释放与结束恢复，不混合攻击阶段。每窗至少 30 秒且 1000 帧，三轮独立进程记录基线 A/A、候选 A/A 和 A/B。

```text
/cmi particle profile off
/cmi particle profile hardware status
/cmi particle profile frames 60
```

保留同前缀 JSON、CSV、profile context 和 debug.log。帧间隔包含交换与限帧；缺少 GPU 样本不是 0 ms。用 `-stages.csv` 比较 `draw.pack.model-shadow.prepare`／`draw.pack.model-shadow.draw`，用 `-submissions.csv` 核对 `shadow_body`／`shadow_carrier`、显示与阴影代次，用 `-poses.csv` 分开相机与光源姿态。GL、CUDA／D3D12 和其他嵌套区间可重叠，不能相加当整帧。原生查询和显示交接分别看 `-spatial.csv`、`-storm.csv` 和 `-storm-display.csv`。

单一因素比较：`python scripts/particles/particle_tool.py frames --manifest manifest.json --output build/particle-engine/frames`，生成 `frames.json`，清单选择 `"comparison":"particle-engine"`；`factor` 为 `common`（只变构建）、`simulation`（只变实际模拟后端）或 `casting`（同构建的 MODEL 投影开／关，需要实际阴影 active／disabled 证据）。每个 `rounds` 项的 `aa`、`candidate_aa`、`ab` 放两个采集 JSON 路径，A/B 顺序为基线、候选。采集诊断为兼容现有格式仍用 `shadow_quality: FULL|OFF`，并不表示保留旧档位。

性能采用候选应同时满足：p50 收益超过 A/A 噪声且不少于 1% 和 0.1 ms；p95／p99 不超过匹配噪声。不同相机、阶段、配置或样本不足的窗口只用于诊断。投影开关的 A/B 是功能成本，不是相同画面的加速证明；如需新旧构建比较，应保持两边均投影并对齐实例数。
