# XeSS-FG 逐输出帧相机旋转重投影与延迟测量

## 启用与回退

这是 Windows x64 客户端实验功能，默认关闭。按 [XeSS-FG 实机验证](xess-fg.md) 配好帧生成，在 Minecraft 的鼠标设置中开启原始鼠标输入，在客户端 TOML 的现有分组内设置以下选项。

```toml
[xessFg]
enabled = true
multiplier = 2
cameraWarp = true
```

保存后关闭再开启帧生成以重建会话。查看日志中的 `Camera input=true, rotation warp=true`。前者表示系统 GameInput 接口创建成功，后者表示 D3D12 管线和 HUD 快照资源已准备好。单张图像是否实际重投影以时间线的 `camera_warped` 为准。设为 `false` 并重建会话即可恢复普通输出。保留 XeLL、原有倍率和刷新调度策略。

只在本地玩家第一人称、鼠标捕获、前台游戏窗口和正常透视投影下修正偏航与俯仰。菜单、失焦、第三人称、望远镜、睡眠、平滑相机、已识别的光影折射或镜头畸变、缺少无 HUD 颜色的回退路径均可能跳过。重置时允许独立修正真实帧，禁用跨重置的历史采样。无法创建 GameInput 或图形管线时保留普通 XeSS-FG。采样失败或无需修正时直接复制原图的中心显示区域。

## 原生分辨率扩边

在启用 cameraWarp 且未请求 DLSS 的会话中，左右各增加 ceil(宽 × 8%)，上下各增加 ceil(高 × 5%)。客户端保持原窗口和 HUD 尺寸。2560 × 1600 对应每侧 205、80 像素，世界目标为 2970 × 1760，像素增加 27.62%。此比例不能直接换算为帧率损失。DLSS 使用自己的重建目标，保留原尺寸和动态角度限制，保护区为零。创建扩边资源失败会走现有的 OpenGL 故障回退路径。

1. XessFgWorldMixin 在世界渲染期间切换到独立颜色和深度目标。投影矩阵 m00、m11 分别乘以显示尺寸与扩边尺寸之比，剔除和世界投影一起调整。焦距按像素保持不变。采集的 camera.csv 记录扩边后的投影视场角。
2. 世界渲染结束时按整数偏移逐像素复制中心到主目标。HUD 在主目标按原分辨率绘制。采集无 HUD 色后，将主目标写回扩边纹理中心，保留四周世界像素。光影自身的内部缩放设置保持不变。
3. 传输保留扩边无 HUD 世界图。生成卡用整数框裁出中心最终色与无 HUD 色交给 SDK。SDK 虚拟交换链、真实 DXGI 交换链和普通复制均使用显示尺寸，静止与转动之间没有动态缩放。生成帧只在中心使用 SDK 色，边缘复用世界快照，无需第二份保护区传输。
4. 几何网格按显示尺寸决定。默认 2560 × 1600 对应 1280 × 800，光影内部缩放可覆盖此值。GLSL 导出深度、物体运动、共享几何和 Arc 深度重建均按 `(uv - 0.5) × 显示尺寸 / 世界尺寸 + 0.5` 取样。SDK 投影焦距与运动矢量比例按轴乘世界尺寸 / 显示尺寸。中心的像素焦距不变。
5. 世界光影及共享 RGB24 基底仍承担扩边成本。固定对称保护区能在反向转动时立即复用另一侧，避免预测错误和逐帧重建资源。判断是否值得改为非对称区域时，按偏航、俯仰正负方向和回摆频率分组查看剩余越界及传输成本。

## 线程和时序

1. 游戏线程在 `RenderSystem.flipFrame` 返回及等待窗口时的 GLFW 轮询结束后读取 GameInput 累计鼠标坐标。下一次 `MouseHandler.handleAccumulatedMovement` 前锁定该基线和灵敏度。每个真实帧只消费一次快照，不向 Minecraft 注入输入。系统 GameInput 与 GLFW 读取之间存在采样误差。
2. `XessFgRuntime.writeCamera` 记录相机角度和投影矩阵的水平、垂直焦距系数。JNI 将数据按值复制到 `PresentJob`，随后写入 `OutputGroup`。输出线程不访问 Java 或游戏对象。
3. 原生呈现线程为每组保存扩边 RGBA8 世界图、显示尺寸 RGBA8 最终色和显示尺寸 R8 遮罩。三个并行组加一个前驱槽，复用前检查当前图和历史图最后一次读取的 fence。四槽约占 158 MiB（2970 × 1760 世界、2560 × 1600 显示）。另计 GL 目标、每个输入槽的 SDK 中心世界图、传输槽及驱动分配。
4. `AsyncOutput` 等待实际输出数量、SDK 写者 fence 和 DXGI 翻转许可。相机组先等命令分配器可复用，提交图像可读和后缓冲可写的资源转换，在现有输出队列上用 fence 确认完成。随后按刷新槽调度，最后读取 GameInput，绘制或复制并 Present。普通组保留单次命令提交。准备等待的移动平均每次更新 1/8，单次输入截断到一个刷新周期。刷新预留量从周期的 3/4 增加该均值的一半，上限一个周期。额外的命令提交与 CPU 唤醒也有成本，需要同时比较真实 FPS 和完整帧间隔。
5. 输出时只改变显示方向。世界坐标、命中检测、点击事件、实体模拟和服务端判定保持原有行为。HUD 的固定准星可能暂时领先游戏实际瞄准方向。

### 旋转模型

设组内有 N 张输出，索引 i 从 0 开始，最后一张为真实帧 B。生成帧以 `t = (i + 1) / N` 在上一真实帧 A 和 B 之间估计原视角。偏航沿最短弧插值，俯仰线性插值。目标角度为 B 加上从 B 的输入基线到当前输出采样的位移，灵敏度系数为 `(0.6s + 0.2)³ × 8 × 0.15` 度/计数，考虑 Y 轴反转和 ±90° 俯仰限制。

着色器将目标像素还原为右、下、前坐标系中的射线，依次施加目标俯仰、相对偏航和逆原俯仰，投回原图做双线性采样。无深度依赖。生成帧原视角是估计值，SDK 的非线性运动补偿、动态 FOV、视角晃动、手部和后处理可能引入误差。

颜色历史和姿态独立判断。输入基线最多 120 ms，重置、序号断裂或历史过期时不跨帧插值。历史颜色要求两轴焦距差各不超过 0.03，偏航和俯仰变化各小于 30°。生成帧允许焦距相对变化不超过 10%，按 t 插值。大角度要求偏航小于 150°、俯仰小于 90°，且相邻 GameInput 基线位移与实测转角逐轴相符，容差为 4° 加实测角的 35%。游戏层原有视角突变、传送等历史重置仍生效。

请求偏航超过 120° 时，仅对上述输入一致、前一段偏航至少 5°、晚期鼠标同向且有新报告、晚期增量至多 240° 的情况尝试有限补偿。两轴使用共同缩放比例。最大分量上限为 0.35 / max(1, fx, fy) 弧度，四角须保持正深度，单边越界至多为对应纹理尺寸的 8.5%。必要时二分十次，在接近上限时用二次曲线平滑过渡。较大请求仍可能存在显著残差。

每侧按最大越界量独立计算二次曲线，将最外射线映射到最后一个有效像素中心。过渡从距纹理边缘约两倍越界量处开始，斜率从 1 降至 1/3，避免整段像素取同一个边界值。原始射线越界且上一真实帧可见时，使用历史无 HUD 图做两像素融合。快速转动仍可能出现外围变形、历史错位和残余角度。没有平移补偿、深度消遮挡或神经网络推理。

### HUD 处理

在呈现队列比较中心最终色和世界图对应区域，任一 RGB 通道差异超过 2.5/255 即写入 R8 遮罩。目标 HUD 像素固定保留，真实帧采无 HUD 世界图。生成帧对中心坐标重新归一化，双线性遮罩非零处改采世界图。靠近 SDK 边界的四个像素过渡到 B 世界图，按目标姿态反投影，B 无覆盖时使用压缩坐标。边缘合成与绘制共用一次全屏调用。动态物体、半透明 UI、手部和后处理仍可能产生误差。

## 背压恢复与复制等待

- 退役序号前进且无压力时累计恢复进度。原因 3 需要三点，每次最多计两点，至少两个干净样本。原因 1、2 仍需八次。重复序号不累计，压力复发清零。
- 重投影开启时，2、3 两类回退且几何槽未满的帧提前取得普通槽，只传最终色和无 HUD 色，不提交深度或运动。共享 RGB24 在基底写入前等待 SDK 输入槽可复用。只有传输槽饱和、缺少颜色对或输入不可用时才退回普通复制。恢复插帧时首张真实帧独立修正。
- 共享 RGB24 开启重投影后，如果延迟申请槽时等待 OpenGL 生产者达到 6 ms，下一正常帧在 XeLL sleep 后、模拟开始前尝试一次生产者等待并轮询 GLFW，达到 10 ms 时最多两次。原生等待超时为 4 ms，窗口消息可以提前唤醒。保留提交前的同步检查。`early_producer_wait_ns` 包含提前等待和轮询，`producer_wait_ns` 记录申请槽期间的等待。比较两项合计和真实帧 P95，避免只看某一段缩短。
- 共享差分复制线程首次观察到 GL 颜色 fence 或遮罩完成时记录 `gl_color_observed_qpc`。时间线的 `submit_to_gl_observed_ms` 和 `gl_observed_to_rtx_start_ms` 相加为 `publish_to_rtx_start_ms`（有舍入误差）。CPU 观察时刻是发布完成的上界，线程晚唤醒会使后半段为负。不要把该差值直接解释为硬件耗时。

## 采集和判读

在相同存档、刷新率、分辨率、光影、倍率和场景负载下，先关闭旋转重投影采两轮基线，再交替开关各至少三轮。每轮包括静止、匀速横转、快速往返、上下转动，保持前台并关闭聊天。示例使用 240 Hz 和 2×，请按实际修改。

```powershell
.\scripts\particles\capture-xessfg-presentmon.ps1 -GamePid <PID> -Seconds 80 -RefreshHz 240 -Multiplier 2
```

在采集期间执行游戏指令 `/cmi particle profile frames 60`。脚本合并同一进程的 PresentMon CSV 和游戏采集结果。已有采集也可使用 `-FrameCapture <JSON> -PresentMonCsv <CSV>` 重新合并。查看 `run/logs/cmi-particle-frames` 下的文件。

- `*-xessfg.csv` 的 schema 17 为每个真实帧预留四组输出。序号从 1 开始。每组依次为 `flip_i_qpc`、`base_i_qpc`、`mouse_i_qpc`、`late_i_qpc`、`warp_mouse_i_qpc` 和 `warp_i_gpu_ns`。分别记录最终 Present 尝试、输入基线采样、基线鼠标报告、输出采样、采用的晚期鼠标报告和 GPU 时间。未执行 Warp 时晚期报告为 -1。缺失数据留空。
- 每组另有 `warp_i_reason`。时间线对应 `camera_warp_reason`，汇总见 `camera.reasons.real` 和 `camera.reasons.generated`。无基线的匹配帧仍计入原因，不计入延迟。
- `warped` 表示执行绘制，`stationary` 表示没有角度修正。`input_mode`、`focus`、`disabled` 分别表示游戏输入条件不满足、窗口或输出采样未激活、管线未启用。`missing_baseline`、`missing_reading`、`missing_view`、`missing_color_pair` 区分基线、晚期读取、视图、颜色对缺失。`projection`、`history`、`stale`、`invalid_rotation` 表示投影、历史、时效或角度检查未通过。
- `*-xessfg-timeline.csv` 增加输出序号、是否执行 Warp 及下表中的时间。先沿用原有的组关联，再按交换链和 Present 起点匹配 2 ms 内最近的提交。丢弃帧、没有显示时刻或无法关联的记录不参与相机统计。
- `*-xessfg-pacing.json` 的 `camera.real` 和 `camera.generated` 分别给出有效样本数及 P50、P95、P99。`camera.displayed` 统计匹配到相机基线的画面和其中的实际重投影数。旧文件没有相机列时保留原统计，新增指标为空。

| 指标 | 定义和用途 |
| --- | --- |
| `mouse_report_to_display_ms` | 最近 GameInput 鼠标报告到 PresentMon 显示时间的估计。按会话去重，50 微秒内重复时间戳只统计首次使用。鼠标报告可能包含按键或滚轮。 |
| `camera_sample_to_display_ms` | 显示时刻减采用的采样时刻。普通真实帧使用 GLFW 轮询边界，重投影帧使用晚期采样。未修正的生成帧没有唯一的输入时刻，留空。 |
| `late_sample_to_display_ms` | 仅统计执行 Warp 的图像，从晚期采样到显示。 |
| `camera_sample_gain_ms` | 晚期采样比 B 的基线晚多少。用于说明输入新鲜度，不能直接作为端到端延迟降幅。 |
| `warp_gpu_ms` | 晚期命令列表的重投影绘制和收尾资源转换。前置转换已移入准备阶段，跨版本比较需同时检查准备等待与端到端指标。 |
| `warp_requested_yaw_deg`、`warp_applied_yaw_deg`、`warp_requested_pitch_deg`、`warp_applied_pitch_deg` | 限幅前后的有符号偏航和俯仰。原始 CSV 以 warp_i_ 开头。 |
| `warp_clamped`、`warp_residual_deg` | 是否限幅及两轴剩余角度的欧氏长度。汇总的 warp_clamp_rate 为有效绘制中限幅比例。 |
| `warp_outside_ratio`、`warp_history_fill_ratio`、`warp_fallback_ratio` | 采集时按 64 × 40 射线网格估算越界、历史可见和剩余越界面积，各自以整屏为分母。忽略 HUD 遮挡与接缝权重，不能作为实际坏像素计数。 |
| `warp_draw_ms`、`warp_queue_ms` | 含边缘合成的绘制 GPU 区间，以及 ExecuteCommandLists 前至首个 GPU 时间戳的校准估计。微小负值可能来自校准误差。 |
| `warp_compensation_ratio`、`warp_pose_only` | 实际应用角度与请求角度的比例。后者为 1 表示生成帧在禁用颜色历史时仍使用相邻姿态。 |
| `warp_pose_jump_deg` | 相邻成功提交且连续 Warp 的估计输出视角差，按最短偏航弧和俯仰的欧氏长度计算。回退、重置或采集中断时留空。含主动转向，不能单独判定抖动。 |
| `warp_writer_wait_ms`、`warp_flip_wait_ms` | 输出线程等待 SDK 图像写完、获取 DXGI 许可的墙钟时间。与 SDK 总 GPU 耗时分开解读。 |
| `warp_ready_wait_ms`、`warp_sample_to_submit_ms` | 分配器复用和前置资源转换至 fence 就绪的 CPU 时间，以及晚期采样至绘制提交的时间。比较排队长尾时同时看这两列。 |
| `warp_snapshot_ms`、`warp_guard_base_bytes` | 每组首个输出记录快照复制与遮罩生成的合计 GPU 时间。共享 RGB24 按包含行及放置对齐的基底大小计算扩边增量，2560 × 1600 为 3,481,600 字节。该值在组内重复，按真实帧去重，已计入跨卡总量。 |

GameInput 使用微秒时间，按读取时的系统 QPC 和 GameInput 当前时间换算。没有报告或报告早于采样一秒以上时跳过。仅在显式采集时提交 GPU 时间戳，等输出 fence 退役再读取。原生缓冲最多 64 条，过载或采集结束时可能缺样。不要以零代替缺失值。保留 PresentMon 自带的 `real_input_to_display_ms`，两套数据来源分开。

**软件测量无法证明物理鼠标到屏幕发光的延迟。** 采样飞行时间、晚期输入与游戏实际消费之间的差异、扫描位置和面板响应都可能改变结果。需要物理结论时使用高速摄影或硬件测量。验收时一起比较真实帧 P95、显示间隔 P99、生成覆盖率、Warp GPU P95、输入报告样本数和实际转动观感。

复测前重启客户端，核对日志中的 guard 和采集 JSON 的 xessfg_config.guardX、guardY 及 xessfg_csv_schema。建议沿用原地高速往返和移动转向两组，记录静止方块、准星、物品栏、天空边缘与快速回摆。按相邻真实帧转角分桶比较 history、invalid_rotation、补偿率和跳变。优先检查非静止执行率能否达到 98%、排队 P95 能否低于 5 ms、晚期采样 P95 能否低于 20 ms。若排队缩短但准备等待或真实帧间隔上升，继续检查总成本。

## 开发和回归

原生代码在 `src/main/native/xessfg`。Windows SDK 需含 `GameInput.h`，运行时动态加载系统 DLL。使用 JDK 21、Visual Studio 2022、CMake 和 XeSS SDK 3.0.2。以下命令假定 CMake 在 PATH 上，SDK 位于项目 build 目录。

```powershell
cmake -S src/main/native/xessfg -B build/xessfg-native -A x64 -DXESS_SDK_DIR="$PWD/build/xess-3.0.2" -DCMI_XESSFG_BUILD_PROBE=ON
cmake --build build/xessfg-native --config Release
$env:PATH = "$PWD/build/xess-3.0.2/bin;$env:PATH"
$probe = ".\build\xessfg-native\Release\CmiXessFgPipelineProbe.exe"
& $probe --offline
foreach ($m in 2,3,4) { & $probe --sdk $m }
python -m unittest discover -s scripts/particles -p test_xessfg_presentmon.py
.\gradlew.bat jar test --tests "*XessFg*"
```

Gradle 打包预编译 DLL。修改原生代码后，在运行 Gradle 前将 Release 目录中的 `CmiXessFg.dll` 同步到 `src/main/native/prebuilt/windows-x86_64/xessfg`，更新同目录 `release.properties` 的 SHA-256。JNI 和 Java 的相机记录固定为 29 个 int64，调整字段时同步更新两端、探针、CSV schema 和合并脚本。

原生相机记录第八项用负数编码回退原因，Java 写 CSV 时将负数统一还原为 -1 并另写原因。GPU 记录每行 23 个 int64，Java 与 DLL 需同步更新。双卡探针向真实 JNI cameraStart 和 cameraView 传入合成基线，检查基线只消费一次，以及无几何真实帧和各倍率的输出。离线测试覆盖角度越界、最短弧、真实帧静止、缺失历史、过期采样及 HLSL 编译。双卡探针使用 RTX 4070 Laptop 与 Arc A750，测试程序通过专用编译宏提供合成晚期位移，验证每个输出序号有成功的 DXGI 提交和 GPU 时间戳。发行 DLL 从 GameInput 读取真实输入。

客户端验收还需覆盖原始鼠标开关、反转 Y 轴、F5、望远镜、平滑相机、Alt+Tab、F11、菜单、传送、Iris 折射及切包。重点检查慢速移动的回弹、准星和文字重影、快速转向边缘、手部漂移与切换后的第一帧。
