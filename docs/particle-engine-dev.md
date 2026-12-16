# 固定 tick 粒子引擎

Storm 默认 `AUTO`，优先选择可用的 OptiX、再考虑 DXR，原生失败时回退 OpenGL；当前实现与待验收范围见[实现状态](rt-single-step-status.md)。保留悦灵、携物、动画、Iris 和独立模型阴影接口。安装见[安装与回退](particle-engine-install.md)，证据范围见[性能验证](particle-engine-performance.md)。

## 粒子坐标约定

- 世界位置在 CPU 上用 double 或整数保存。上传前先减去 `ParticleSpace` 的整数原点，再转成 float。速度、朝向、绑定偏移和已经相对相机的输入不做这次平移。
- 普通粒子与包裹使用 256 格对齐的原点，相机任一轴离开 192 格时切换。更新阶段在原有遍历中平移存活粒子和 Hex 历史位置。显示插值先将上一代位置对齐到当前代。原点随粒子池提交，失败则撤销暂存值。
- 风暴激活时确定独立原点。风暴成员、金粒、羽毛、碰撞地形、动画及攻击状态共用该坐标系，显示时转到普通池空间。OpenGL、OptiX 和 DXR 共用局部输入约定。异步结果按采样时的原点还原世界坐标。
- 粒子记录仍为 64 字节。常驻方块发射源每条 48 字节，其中方块整数按原始位传输，先做整数减法再合并小数。网络协议 42 要求两端同步更新。
- 回归时检查正负 29999984 附近的亚格运动、跨原点插值、暂停恢复、回读、落柱与移动地形。风暴原点在同一次激活期间固定，超长距离连续追踪需单独评估局部坐标幅度。

## 调度与状态

`ParticleSimulationClock` 使用世界游戏 tick，步长 0.05 秒。显示帧最多提交两个有序补偿步，剩余 tick 保留；暂停不推进。首次进入世界从当前 tick 开始，不重放进入前的历史。生命周期和攻击事件在模拟路径处理，接触按攻击/目标去重；迟到读回按其原采样时间核对攻击窗口。

原生 Storm 播放独立使用原生输入的递增逻辑 tick，加客户端 partial tick，固定延迟两 tick；GPU 历史时间戳使用同一逻辑时间域。世界时间校正不再重建播放锚点，真实积压仍照常计数。

`ClientGpuScene` 将输入、模拟、接触审核、发布和显示整理分开。普通粒子及外部生产者仍通过通用池导入、压缩和发布；这些工作只在模拟 tick 执行。Storm 另有两个按稳定成员索引寻址的运动状态数组，通用池重排不会改变运动身份；当前实现以通用池作为玩法适配边界，每 tick 将接触及地形修正后的精确状态写回稳定数组。容量固定为 131,072，未按显示 FPS 重建模拟。

玩法状态与显示状态分开。三个 `ModelRenderPublication` 槽冻结发射器、姿态、动画和携物输入，输出插值模型池和绘制索引。模拟压缩生成当前槽位到前态的映射，显示不再重建身份哈希。出生、死亡切换及显式传送使用当前状态，连续字段由类型声明；尺寸、亮度、帧和攻击标记不参与身份匹配。显示池不会写回模拟池。主绘制与阴影使用同一显示池、代次、动画和插值时钟，但分别生成相机和光源可见列表。显示槽只在退休 fence 完成后重用；无空槽使用当前完整 GL 发布，不等待。

模型动画、Dome 姿态及后续 MODEL 资源的纹理单元以 `particle-resources.json` 和 `ShaderPackProgramCompiler` 的保留范围为准。物流走独立绘制路径。最终模型材质、携物几何与光影包绘制继续走光栅接口。

## 空间查询

OpenGL、OptiX 和 DXR 共用 `chunks/storm_probe.glsl`。每个需要避让的成员每模拟步采样一次，预测范围为 0.10 秒。稳定成员编号与源 tick 决定采样相位，六步中三次朝前，另三次分别采样 25° 锥面上相隔 120° 的方向。固定场景下六步累计权重与原双探针相同。运动中的成员可能短暂穿插。双探针和四探针保留用于对照验证。

编队按轨迹和时钟跟随。成员之间仅做软避让，地形碰撞、脱困和玩家命中使用独立判定。OpenGL 的 `dome_audit.comp` 负责集结就绪、受阻退出、攻击完成和计数，保留返回姿态过渡。运动查询结果与当前 ABI、身份、时间和位置匹配后才参与转向。地形代理仅在版本变化时复制到 OpenGL 查询输入。

可用 `scripts/particles/gpu.init.gradle` 的 `runParticleSuite -PparticleSuite=StormProbeGpuValidation` 检查六步累计方向、最近距离和 GL 索引耗时。三端对照先用 `scripts/particles/validation.init.gradle` 执行 `validateStormDisplayTransferGpu -PstormProbeTrace -PbenchmarkOutput=build/benchmarks/storm-probes`，再加 `-PstormDxr` 生成 DXR 轨迹。最后用前一个 GPU 脚本运行 `StormProbeTraceGpuValidation`，从 OptiX 的首步位置和速度开始回放。测试覆盖 256 名成员、48 步空旷场景，按成员和 tick 比较位置，不依赖 GPU 输出顺序。上述脚本使用 `--no-configuration-cache`。

三个后端的风暴运动索引每四步完整构建一次，中间三步复用拓扑并按当前成员状态更新包围盒。成员数量、身份、静态地形变化或 tick 不连续会提前重建。GL 复用已排序的叶序和父子链接，仍检查每行有效性并重置内部节点的归并计数。OptiX 更新 IAS，DXR 原地更新 TLAS。可见性查询不使用这个周期。用 `validateStormDisplayTransferGpu -PstormMovingOnly` 及其 `-PstormDxr` 变体测量原生构建和遍历，按完整周期取均值，避免只统计更新步。

动态地形的世界包围盒使用两个端点姿态的并集，按旋转半径与弧度平方的乘积保守扩张。纯绕 Y 轴旋转时竖向只保留浮点余量。三端共用 `storm_moving_collision.glsl`，直立箱体检查五个独立分离轴，倾斜箱体保留通用十五轴判定。用 `StormGeodeGpuValidation` 验证平移、旋转扫掠和未知区域，用 `StormMovingTerrainTest` 检查中间姿态的覆盖范围。

GL 使用 GPU Morton 排序、Karras LBVH 和有界栈遍历，输出最近距离和方向。每射线最多 256 节点，预算耗尽返回未知，不转全池枚举。

OptiX／DXR 原生所有者维持持久成员状态和地形碰撞索引；控制、反馈与显示输出分别交接。不同后端使用同一玩法／身份契约，不应从一个后端的探针时间推断另一后端或完整帧的成本。

三个原生控制槽与三个显示槽独立，输入有序完成、消费；共享显示槽还须等待 GL 栅栏退休。迟到、错误和已销毁身份的结果也消费一次，仅当前身份的有效显示可发布。显示槽满时控制 tick 继续推进。AUTO 故障时切换到 OpenGL；显式 OptiX／DXR 保留最后有效显示，已提交的旧资源继续退休。

主视图共享不透明深度用于风暴 MODEL／LOD 的显示剔除，不是 RT 查询。Iris 阴影另按光源规则筛选 MODEL，不依赖主视图或运行时 RT 可见性；见 [MODEL 阴影](particle-shadow-quality.md)。

## 原生边界与维护

能力回执校验：空间查询保持 128 字节帧头、64 字节输入和输出、两种探针预算及 0.10 秒预测范围；Storm tick 头为 272 字节，追加地形基准修订和新修订。碰撞增量在原生工作线程应用，主表最多八次探测，溢出区按有符号坐标字典序二分查询。普通 Gradle 构建不编译 OptiX／DXR 模块，客户端不编译设备源码、不分发 SDK 头文件。

NVENC/NVDEC 不接入在线模拟。历史原型与 R6–R9、分页、融合力、COPY 和 Tensor 路线保存在冻结归档中，不再参与当前构建。活动 Hex、物流、光影和地形验证保留；统一 GPU 入口按需编译测试夹具依赖，兼容 Gradle 任务仅作为业务内部入口。

## 其他生产者与材质

`ParticleTypes` 注册类型与 shader hook；`EmitterSpec` 描述发射器，`ParticleAppendTarget` 是外部生产者导入边界。发射请求、脏 header 和 kill 输入在成功提交后消费，失败会重试。生产粒子记录仍为四个 vec4，不改变网络协议。Hexcasting、持续图案、Shared Fate 和物流保留各自业务实现，不依赖原生 RT。

材质继续分为 OPAQUE、ALPHA、ADDITIVE、MODEL、HEX_PATTERN 和 PACKAGE。OPAQUE 写深度，ALPHA 与 MODEL 使用现有深度分区排序，ADDITIVE 最后绘制；Hex 图案和物流使用各自的几何与发布接口。模型人口索引独立于相机剔除，离屏成员继续参与玩法、阴影和反馈。不得用主相机可见性替代碰撞或攻击候选集合。

资源重载由 `ParticlePrograms` 原子发布完整 GL 程序集；未发布的源码不会混入活动程序。`GpuFrameCoordinator` 管理模拟发布代次，GL 状态边界恢复外部程序、SSBO、图像及纹理绑定。玩法检查使用当前提交池，模型绘制使用 `particleDrawBufferId()`、冻结 header 和动画输入。
