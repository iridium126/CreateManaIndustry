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
/cmi particle shaderpack status
/cmi particle profile frames 60
```

保留同前缀 JSON、CSV、profile context 和 debug.log。帧间隔包含交换与限帧；缺少 GPU 样本不是 0 ms。用 `-stages.csv` 比较 `draw.pack.model-shadow.prepare`／`draw.pack.model-shadow.draw`，用 `-submissions.csv` 核对 `shadow_body`／`shadow_carrier`、显示与阴影代次，用 `-poses.csv` 分开相机与光源姿态。GL、CUDA／D3D12 和其他嵌套区间可重叠，不能相加当整帧。原生查询和显示交接分别看 `-spatial.csv`、`-storm.csv` 和 `-storm-display.csv`。

单一因素比较：`python scripts/particles/particle_tool.py frames --manifest manifest.json --output build/particle-engine/frames`，生成 `frames.json`，清单选择 `"comparison":"particle-engine"`；`factor` 为 `common`（只变构建）、`simulation`（只变实际模拟后端）或 `casting`（同构建的 MODEL 投影开／关，需要实际阴影 active／disabled 证据）。每个 `rounds` 项的 `aa`、`candidate_aa`、`ab` 放两个采集 JSON 路径，A/B 顺序为基线、候选。采集诊断为兼容现有格式仍用 `shadow_quality: FULL|OFF`，并不表示保留旧档位。

性能采用候选应同时满足：p50 收益超过 A/A 噪声且不少于 1% 和 0.1 ms；p95／p99 不超过匹配噪声。不同相机、阶段、配置或样本不足的窗口只用于诊断。投影开关的 A/B 是功能成本，不是相同画面的加速证明；如需新旧构建比较，应保持两边均投影并对齐实例数。

## 整帧 CPU 归因

有 `cpu_timeline` 元数据的窗口同时导出 `-cpu.csv`。用 `frame` 关联主表和 `-stages.csv`。主表的 `interval_ms` 截止于当前帧头，CPU 表的 `next_interval_ns` 从当前帧头算到下一帧头，后者适合查本帧工作造成的卡顿。第一帧排空时补齐最后一行，未取得下一帧头时记为 NaN。

每行记录渲染线程的互斥墙钟时间，单位为纳秒，包含线程被抢占、GC 和驱动等待。单凭这些数据不能区分等待原因。跳过的阶段为零。所有阶段之和等于 `next_interval_ns`，从 `maintenance_ns` 到 `capture_end_ns` 的和对应主表的 `cpu_submit_ms`。

| 字段（省略单位后缀） | 范围 |
|---|---|
| maintenance、capture_begin、pre_tasks | 帧头资源退休与回放轮询、采集准备、游戏前置工作 |
| tasks、tick_loop、tick | 调度队列、循环外围、客户端 Tick 累计，次数见 tick_count |
| sound_and_setup、input_and_hooks | 声音与目标准备、鼠标与渲染前钩子 |
| game_pre、world、game_post | GameRenderer 内的世界渲染前、完整世界渲染（含进入和退出）、世界渲染后 |
| post_hooks、blit、capture_end | 渲染后钩子、画面输出准备与拷贝、采集收尾 |
| display、post_display、limiter、tail、between | updateDisplay、限帧前工作、限帧、yield 和剩余帧尾、采集尾部及下一帧头之前的空档 |

运行 `python scripts/particles/analyze_client_frame_budget.py <采集主JSON> <新报告JSON>`。报告中的 `cpu_timeline.p99_frames` 是达到或超过 P99 的工作帧号，`p99_frame_phases_ms` 仅统计这些帧。与 `phases_ms` 的同项比较，禁止相加各项分位数。进一步查世界渲染时查看同帧嵌套阶段，尤其是 MODEL 投影准备和绘制。确认实际路径为 active 且存在有实例的投影提交，单独开启配置无法证明投影已执行。

## 自动节流

`particles.autoThrottle` 与 `profile off` 独立。控制器用异步 GPU 耗时的指数移动平均调节新发射量，涵盖普通发射器、羽毛和金粒子等。风暴成员数量、完整模拟及 MODEL 投影不随该比例缩减。可为发射密集场景保留此功能。测量投影成本时设为 false，避免发射量变化干扰比较。仅启用节流时保留控制器需要的总耗时查询，MODEL 投影子阶段查询只在详细诊断时运行。
