# 悦灵风暴验证入口

离屏、单测与 GameTest 验证按改动选择；真实客户端验收单独记录。原始结果写入忽略的 `build/benchmarks/`，历史测量不进入 Git。

## 选员与成员表更新

在同一台机器、同一 JDK 下比较选员热态开销。测试为 4,096、65,536 和 131,072 名成员各预热 20 次，再测量 40 次。每次推进一刻并分配一组 64 人星柱，包含空间桶复用和超出位移上界时的重建。结果包含中位数、P95、当前线程平均分配字节数，以及成员顺序和最远距离的联合校验值。首次分配、冷启动和实际服务器整刻耗时需另测。

`StormNearbyRosterTest` 逐轮对照全量重建的成员顺序与最远距离。`StormTerrainCoverageTest` 验证区段并集、负坐标、高度裁剪和重叠路径退出。`StormCargoProjectionTest` 验证同一字内的外观变化和双缓冲重置。Starfall 离屏任务还会写入候选导航数据、中止该帧、增加一名成员，并检查旧成员回滚与新增范围清零。

```powershell
$env:CMI_ROSTER_BENCH = '1'
try {
    .\gradlew.bat --offline --no-configuration-cache test --tests '*StormRosterBenchmarkTest' --rerun-tasks
    Select-String -Path build/test-results/test/*StormRosterBenchmarkTest.xml -Pattern 'members='
} finally {
    Remove-Item Env:CMI_ROSTER_BENCH
}
```

`StormNearbyRosterTest` 覆盖同刻多轮选员、重新播种、规模变化和返程罚值。`StormMemberRegistryTest` 覆盖任务换主、紫晶球席位和仓储扣料回滚。`StormRosterUpdatesTest` 在 CPU 上检查两个缓冲区独立消费更新、跨槽位换主和零散上传合并。实际驱动验证使用下方的 Starfall 和 Dome 离屏任务。

## 构建与行为检查

从仓库根目录运行，所有复用main／GameTest输出的Gradle进程串行执行。GPU工具使用隐藏GLFW窗口与真实OpenGL 4.5驱动，不启动游戏客户端；不可用或跳过不计通过。示例的 `--offline` 仅适用于依赖已下载的环境。

```powershell
.\gradlew.bat build --offline --no-configuration-cache
.\gradlew.bat test --tests '*allaystorm*' --offline --no-configuration-cache
```

| 改动 | 保留的检查 |
| --- | --- |
| 定义、增长、调度 | Persistence／CommandTree／StormAttackDraw／StormRingOrbit及三种攻击规则测试；外循环5秒上限、新offer来源与返程有效距离由StormOuterLoop／StormMemberReturns／StormNearbyRoster覆盖 |
| 网络、身份与回收 | Packet／WaveSlots／StreamClock／GatherRules／ColumnSnapshotSync；旧维度、旧epoch、旧订阅和迟到完成不能复活状态 |
| GPU布局与交互 | StormClientContract的布局／字节码行为、动画存储、当前帧发布和MODEL交互 |
| GPU 悦灵采样与互动 | StormInteractionSamplesTest 验证每维度预算、来源回退及旧帧过滤。风暴 GameTest 覆盖弹射物原版结算和已注册的 Hexcasting 图案 |
| 裂口与时钟 | RiftRules／Payload／ClientState／RenderFrame、真实Mixin ABI和原版天空时钟查询；Julia资源与投影共用JuliaProjectionMathTest |
| 运输与恢复 | RiftTransaction／Journal／PlotCoordinates／PlotVerification及独立服务端故障／重启矩阵 |
| LOD | StormLodTest的有界编码、双采样、冻结定义、订阅高水位和配置滞回，以及生产GPU验证 |

只断言旧字段不存在、旧源码拼写或复演已删除实现的测试不再维护；当前行为、Java／GLSL布局及实际二进制ABI检查保留。

## GPU正确性与性能分开运行

统一用[结果运行器](../scripts/benchmarks/run.py)保存命令、退出状态、源码元数据及完整日志；也可直接Gradle加`-I scripts/particles/validation.init.gradle`。不要把源码链接、隐藏窗口内核结果或单次更低耗时当作整帧／实机验收。

| 改动范围 | GPU任务 |
| --- | --- |
| LOD位置、档位、距离硬切、透视尺寸、遮挡 | `validateStormLodGpu` |
| LOD当前性能 | `benchmarkStormLodGpu`，按需测解析计算、50000普通OPAQUE常驻keygen基线、两档绘制和目标合成 |
| Julia形状／投影 | `validateJuliaProjectionGpu`，保留独立原始迭代oracle |
| 无包／Iris天空、云与状态恢复 | `validateRiftSkyGpu`、`validateRiftReplayGpu`、`validateVanillaRiftHighLevel`；高层工具实际经过ShaderInstance／BufferUploader |
| 原生包／悦灵材质 | `validateNativeRiftPacks`、`validateModelMaterialGpu`；实际include／AST／驱动链，按需追加`validateShaderPackSamples` |
| 原生／MODEL动画与存储 | `validateAllayAnimationGpu`、`validateModelAnimationStorageGpu`、`validateModelPopulationGpu` |
| 主绘制／独立阴影／重载 | `validateModelShadowGpu`、`validateModelShadowIrisGpu`、`validateParticleProgramsGpu` |
| 运动与专用碰撞 | `validateStormMotionGpu`、`validateStormCollisionGpu`、`validateStormDepenetrationGpu`、`validateStormNavigationGpu` |
| 已提交帧互动采样与位移 | `validateStormDisplayTransferGpu -PstormInteractionOnly`（OpenGL、OptiX），加 `-PstormDxr` 验证 DXR |
| Starfall、Helix、Dome | `validateStarfallColumnGpu`、`validateStarfallGpu`、`validateHelixGpu`、`validateDomeGpu`、`validateDomePoseGpu` |
| Helix 锥尖突刺 | `validateHelixGpu -PhelixFormationOnly` 检查 4096 个参考点的展开、间距与速度。用 `validateStormDisplayTransferGpu -PstormHelixOnly` 检查 OptiX 的 4096 人实测轨迹与空中交会，加 `-PstormDxr` 检查 DXR |
| 圆环分组与暂停地形上传时的破坏／恢复 | `validateStormCollisionGpu -PstormRingOnly`（OpenGL）、`validateStormDisplayTransferGpu -PstormRingOnly`（OptiX）、同一任务加 `-PstormDxr`（DXR） |
| Dome真实集结／路径／地形／退出 | `validateDomeGatherGpu`、`validateDomePathGpu`、`validateDomeTerrainGpu`、`validateDomeExitGpu` |

```powershell
python scripts/benchmarks/run.py validateStormLodGpu --offline
python scripts/benchmarks/run.py benchmarkStormLodGpu --offline
python scripts/benchmarks/run.py validateJuliaProjectionGpu validateRiftSkyGpu validateRiftReplayGpu validateVanillaRiftHighLevel --offline
```

天空夹具优先从 Minecraft 运行时 classpath 加载原版资源；环境没有这些资源时，用 `-PvanillaResourceRoot=<同版本客户端资源解包根目录>` 显式指定，不依赖本地 .refs。

燃烧室 MODEL 合批和 Iris 顶点路径使用 `validateParticleProgramsGpu` 与 `validateModelShadowIrisGpu -PburnerIrisModelOnly` 验证。`validateParticleProgramsGpu -PburnerModelsBenchmark` 另测 0、1、8、32、128 只燃烧室。报告为固定镜头和姿态下的离屏 CPU 提交耗时及提交次数，原模型对照执行原版网格写入和上传。

LOD默认仅执行成员身份、种子／位置、死亡／覆盖位图、视锥／档位、当前MODEL／OPAQUE硬切、MRT／深度和GPU顶点投影回归，输出`storm-lod-projection.csv`。基准才输出compute／resident-keygen／render CSV及composite计时。

`validateStarfallGpu`还覆盖共享旧路径、圆环及未参战主体不漂向原点，与独立星柱工具不重复。Dome运动／反馈变化追加30／60／144／240Hz、不规则步长、延迟和时钟环绕任务；地形矩阵使用生产START及实际完成反馈，不能用预计时间冒充真实就绪。导航可用`-PnavigationQuick`定位；定位模式不替代完整矩阵。

Dome地形参数保留`-PdomeTerrainPlans=<生产START矩阵>`、`-PdomeFps`、`-PdomeJitter`、`-PdomeReturningTraffic`及过滤项；诊断故障注入必须标明。

锥尖突刺的原生测试从已集结的位置开始，目标在 54 格外以 24 格／秒横穿，含爬升分量。测试用独立求解的交会轴发射，要求新旧终止面之间有实际接触，先导成员先越面，七个后续锥仍在推进。服务端的历史采样、轴向生成和 LOCK 另由 `HelixAimTest` 与 `StormMajorAttackGameTests` 覆盖。

## 服务端与离线资源

整座试炼密室的原版 Jigsaw 采样、掩码测试与 Sable 厚岩层测试见[试炼密室搬运验证](allay-storm-trial-chambers.md)。

```powershell
.\gradlew.bat -I scripts/allaystorm/gametest.init.gradle runGameTestServer --offline --no-configuration-cache
.\gradlew.bat -I scripts/allaystorm/gametest.init.gradle runGameTestServer -PstormWithoutHex --offline --no-configuration-cache
.\gradlew.bat -I scripts/allaystorm/gametest.init.gradle -I scripts/allaystorm/without-biotech.init.gradle runGameTestServer --offline --no-configuration-cache
.\gradlew.bat -I scripts/allaystorm/rift-gametest.init.gradle runGameTestServer --offline --no-configuration-cache
.\scripts\allaystorm\validate-rift-restarts.ps1
.\scripts\allaystorm\validate-rift-restarts.ps1 -Sable
python scripts/allaystorm/rebuild_dome_v4.py
python -m unittest discover -s scripts/allaystorm -p test_dome_v4_tools.py
.\gradlew.bat renderJuliaOffline --offline --no-configuration-cache -I scripts/particles/validation.init.gradle -I scripts/art/julia-offline.init.gradle
python scripts/art/julia_verify.py
```

常规风暴 GameTest 通过开发运行时加载 Create-Biotech 2.0.1。叠加 `without-biotech.init.gradle` 会在单独目录启动同一套风暴测试，并验证模组缺席。GameTest 使用隔离目录，故障注入不读写 `run/saves`。重启脚本的普通模式默认验证全部六个阶段；`-Sable` 默认覆盖 PREPARED、PARTIAL、COMMITTED、CHECKPOINTED。普通乘骑、Create、Sable／Simulated 结构、库存／连接／离线乘客及各日志阶段的恢复检查见[裂口与传送](allay-storm-rift.md)。

### 搬运编队和竖井

以下任务使用 `-I scripts/particles/validation.init.gradle`。原生用例默认使用 OptiX，加 `-PstormDxr` 运行 DXR。

| 入口 | 检查项 |
|---|---|
| `validateStormGeodeGpu` | OpenGL 井内准入、凹陷、突檐出口、转向、超时、空中组装和局部追逐 |
| `validateStormDisplayTransferGpu -PstormInteractionOnly` | 实际原生模块接收静态阻挡、单列更新和零上传复用，检查释放速度 |
| `validateStormDisplayTransferGpu -PstormGeodeOnly` | 编队第 64 槽的集结、抬升、动态追逐、释放和回执 |
| `validateStormDisplayTransferGpu -PstormShaftPressure` | 同一批 32768 名已附着成员交替从圆井和投影井释放，统计 GPU 步进时间 |

RTX 4070 Laptop 离屏实测，32,768 人同时释放，交替执行两种几何，各取预热后 20 个样本。记录发布前的 GPU 阶段计时之和，单位 ms，不包含 Java 编码和客户端渲染。

| 路径 | 圆井 P50 | 圆井 P95 | 投影井 P50 | 投影井 P95 |
|---|---:|---:|---:|---:|
| OptiX | 0.434 | 0.477 | 0.650 | 0.676 |
| DXR | 0.409 | 0.414 | 0.412 | 0.417 |

另跑 `-PstormGeodeOnly -PstormDxr` 时，RTX 4070 Laptop 单卡正常退出。Arc A750 在混合枚举与单卡两次运行中均完成第 64 席位的追逐、避障与释放断言，随后停留在 `StormDxrNative.closeStormControl`。单卡进程运行约 209 秒后手动终止，关闭路径仍需排查。上表没有使用 Arc 数据。

### 紫晶洞发射与落地特效

预览只在本机绘制，不生成实体或破坏方块。半径范围为 2 到 12 格，默认 4.5 格。威力范围为 10 到 20。落点取准星前方 128 格内的碰撞面或液面，未命中则放在视线前方。

| 命令 | 验收重点 |
| --- | --- |
| `/cmi particle emit storm_geode_launch [radius]` | 观察 3.2 秒弧线飞行的蓝白鞘套、蓝紫尾流和金橙色烧蚀碎屑 |
| `/cmi particle emit storm_geode_strike [radius] [power]` | 从飞行连续预览到落地。默认威力约 11.44，对应 257 方块的标准球。命中时停止注入，尾流余段在 0.65 秒内消散，交接处应无黑帧或双重亮斑 |
| `/cmi particle emit storm_geode_impact [power] [radius]` | 直接预览撞击，默认威力 16。观察接触闪光、壳体崩解、火球、少量独立带火烟迹和最后升起的烟柱 |

分别在陆地、水面试用 `storm_geode_strike 9 18`，对照 `storm_geode_impact 18 9`。水面应转为蒸气，无灼热破片和地面火光。检查墙体遮挡、连续三次撞击、暂停、切世界和 F3+T。实战中选取大小不同、偏心或有缺口的天然 sublevel，检查崩解起点与最后一帧表面是否贴合，爆炸规模是否跟随可见外壳，烟尘是否能随坑壁变化进入新挖出的空间。

以上预览不触发服务端破坏。实战验收需两端同版。检查平地、山壁、地下空腔、入水和多人旁观，确认破片模型与烟迹重合、落地后只能放置或掉落一次，关闭 GPU 效果后真实方块仍可见。将 `[storm] stormGeodeFragmentLimit` 设为 0 时应只有视觉碎屑与普通掉落。检查非原点爆坑周围的残骸，关闭 `mobGriefing` 复核保护。

`StormBlastGameTests` 验证按球壳向外破坏、远坐标坑沿、掉落与实体互斥、生成及放置否决、存档和落地。带 `-PgeodeSable` 的 `StormSableBodiesGameTests` 在实际空心洞体命中后核对服务端半径和破片坐标。离屏验证还检查第 12 个实体烟迹槽位，避免与气体占用位冲突。

需要 OpenGL 4.5。客户端 `allayStorm.geodeLaunchEnabled` 和 `allayStorm.geodeImpactEnabled` 分别控制飞行和落地，二者共用 `geodeImpactQuality`。默认 MED 的飞行气体场为 192×96×96。离屏检查使用真实驱动，输出到 `build/benchmarks/current/`，不覆盖游戏内光影包和多人帧率验收。

`validateGeodeLaunchGpu` 还会生成 `geode-launch-voxels.png`。图中来流从左向右，浅紫色为方块截面。上半图的单层壳体应隔绝热气体，下半图打通前后孔洞后应有气体贯穿。验证另行对照旋转后各压力格的占用，检查固体内速度、密闭内腔热量与自转时的纹理复用。实机需另选带缺口的天然晶洞，检查旋转时鞘套和烧蚀点是否跟随真实表面，飞行中破坏方块后边界是否更新。

`validateGeodeImpactGpu` 生成连续撞击九帧图 `geode-impact.png`，检查气体和速度场继承、偏心空壳与矿物差异、破片烟迹、入水冷却、并发模拟和降档前后的烟量。各阶段计时只覆盖 GPU 模拟、破片、火花与光场，不含相机光线步进和场景合成。

```powershell
.\gradlew.bat --offline --no-configuration-cache -I scripts/particles/validation.init.gradle validateGeodeLaunchGpu validateGeodeImpactGpu validateWorldEffectsGpu
```

### 紫晶洞上升碰撞过滤

紫晶洞上升过滤随 CMI 发布，在 Windows x64 和官方 Sable 2.0.6 NeoForge 上默认启用。负责物理模拟的实例使用官方 Sable JAR 和 CMI JAR。仍装有旧补丁版的实例应先换回官方 Sable 2.0.6。Linux、其他 Sable 版本或指纹不匹配的构建使用正常地形碰撞。需要手动回退时，可加 JVM 参数 `-Dcmi.geode.sableExtension=false` 并重启。

CMI 校验已加载的官方 Rapier DLL 后，在服务端线程借用当前场景。扩展首次启用时为该场景的静态地形设置独立碰撞组，在 `LIFT` 期间只切换目标紫晶洞的组。这依赖已验证的 Rust 内存布局，更新官方 Sable 二进制前须重新验证，不应只更新指纹。常规 Gradle 构建使用仓库中的预编译 DLL。重新构建扩展时，从 Windows x64 MSVC 开发者终端运行以下命令，需要 Git、Python 3.10+ 和 Rust `nightly-2026-01-29`。

```powershell
python scripts/allaystorm/sable-lift/build.py --test --install
.\gradlew.bat -I scripts/allaystorm/gametest.init.gradle runGameTestServer '-PgeodeSable'
.\gradlew.bat -I scripts/allaystorm/gametest.init.gradle runGameTestServer '-PgeodeLegacySable'
```

GameTest 覆盖解除已有的静态井口接触、保留其他 sublevel 的接触、出井及中止时恢复碰撞，以及发射后的触地爆破。可用 `-PgeodeDisableTerrainFilter` 验证手动回退，或传入另一个可启动的 2.0.6 构建来验证指纹检查，例如 `'-PgeodeUnverifiedSableJar=路径'`。

圆环 GameTest 覆盖并发预留、穿人、方块截停、单次爆炸、保护规则及固定随机种子下与原版的破坏范围对照；`StormRingOrbitTest` 校验轨道半径、环心弦长间距、旋转方向、重叠容差和 8 层 4 格垂直间距。悬停 15/16 门槛及损失 1 名成员后的续行依赖 GPU 样本回读，只能在实机验证。压测在同一 tick 中分别执行 16 和 64 次威力 5 爆炸，输出 p95 毫秒数。实机可将 `stormManaRingChance` 设为 `1.0`，在露天生成风暴并等待集结，再检查构图、光束和洞口。测试多人并发时可切换三种模拟后端复测。

Dome重建保留独立解码、弧长、连续运动／间距／闭合流线证书与无损源控制点，候选留在`build/`，不自动替换生产二进制。Helix生成也须显式指定候选输出。工具与依赖见[scripts/allaystorm](../scripts/allaystorm/README.md)。

Julia离线工具只渲染当前c=-0.5，写`build/julia-offline/parameters.json`及三视图／原始覆盖；CPU工具只复核该参数。`julia_runtime_boundary.py`用于重建运行时边界候选，默认写到 `build/julia-runtime-boundary`。只有实际修改形状时才比较候选并经审阅手动提升，不覆盖生产或设计参考资源。不要恢复候选扫描／旧参数发布脚本作为默认入口。

## 性能与发行

同机、固定输入与分辨率、预热后三轮，分别记录生成／计算／绘制／合成、CPU提交、显存、上传／读回及整帧。冷编译、缓存命中、首次非零执行和稳态分开；不清除用户驱动缓存。当前任务及规则见[性能结果规范](benchmarks/README.md)。

历史测量报告不进入 Git；当前结果以本次运行日志为准。

发行包来自`build/libs/`，`audit_storm_package.py`检查生产类、着色器、协议及模板，排除证书、离线控制点、测试类和GameTest夹具。两端升级并重启，F3+T不更新Java类。后续渲染改动回归距离边界、暂停、死亡、STOP重召唤、切维度、资源重载／缩放及无包／八包；运输组合与authority交接保留独立实机范围。
