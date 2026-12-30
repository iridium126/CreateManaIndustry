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

### 悦灵风暴实体片元分析

使用现有 MODEL 基准的冻结参照、`run/mods/irisveil-*.jar`、`run/shaderpacks` 中的包和支持 OpenGL 4.5、ARB_pipeline_statistics_query 的驱动。每轮使用独立输出目录，防止混入之前的包或不完整样本。以下命令在已有 Gradle 缓存时使用，按需用逗号分隔的包名子串选择样本。

```powershell
.\gradlew.bat --offline --no-configuration-cache -I scripts/particles/validation.init.gradle benchmarkShaderEfficiencyGpu -PstormFragments -PbenchmarkOutput=build/benchmarks/storm-fragments '-PmodelDrawPack=Bliss,BSL,Complementary,IterationRP,iterationT,photon,Sildur,Solas,Sundial' -PdrawSamples=36
python scripts/particles/summarize_storm_fragments.py build/benchmarks/storm-fragments
```

`StormFragmentProbe` 仅在该诊断开关下接管原 A/B 验证。按包加载实体程序，使用当前 96×64 图集中悦灵和剑的原图、SPLIT 网格、动画输入、固定昼间合成资源。1920×1080、70° 视场、5 万个成员、3125 把剑，深度 35～85 格，分别向屏幕铺开和向中央集中。单采样、GL_LESS、RGBA32F 颜色附件、深度 32F，Ghost 在附件 0 用直通 Alpha 混合并写深度。没有模拟、LOD、投影绘制、真实世界阴影、包专属混合与后处理。默认配置和本机选项可有差异，按摘要目录查看实际 GLSL 和 options JSON。

每包的 times.csv 保存预热 12 轮后随机交错的分段 GPU 时间戳差（微秒）。summary.csv 的时间与差值均为毫秒，差值取配对差的中位数。native 为原程序，aa 复用相同程序估计抖动。flat 无裁剪且输出常量，cut 保留原 discard 后覆盖输出，alpha 另保留附件 0 的 Alpha。比较时考虑驱动消除死代码、插值、深度提前拒绝与带宽变化，差值不可直接解释为单条指令耗时。三种已识别的前向光照程序另测移除主阴影调用（shadow）、移除整段光照调用（light）、简化纹理裁剪（tex）。后者只用于计时，不能据此认定等价。空项表示未拆分。

counters.csv 单独回放一次。invocations 取片元调用查询，alpha_pass 为深度恒通过时保留的样本，depth_pass 为正常通过样本，unique 按段比较绘制前后深度，union 只数最终非清屏深度。单采样且无自定义深度写入时，全段 repeat_pct 按 1 − 无裁剪的光栅覆盖并集 / 原程序调用数估算，包含必要的透明叠加和裁剪尝试。rewrite_pct 按 1 − 实际覆盖像素 / 通过样本计量重复写入。两者均不能直接作为可节省的比例。

ghostBase 只对 Ghost 禁用 mip 过滤，base 对三段禁用。mip-summary.csv 仅比较已确认附件 0 为颜色的程序，保留主体与剑的深度，清空颜色后单画 Ghost。weighted 从原图按 Alpha 加权计算悦灵区域的 mip RGB，保留驱动生成的 Alpha。亮度指标为黑底合成 RGB 加权和除以 Alpha 总和，属于后处理前的相对指标。运行时采样策略不受此测试影响。

### 悦灵 mip 颜色与 Ghost 遮挡

生产路径在图集加载时保留驱动生成的 Alpha，只将悦灵 32×32 区域的各级 RGB 改为从原图按 Alpha 加权求得的直通颜色。全透明块、原图及剑、货物、羽毛和 LOD1 独立区域保持原值。加载时读回四级小块共 1360 字节，绘制时仍用原来的 mip 过滤。共用该区域的普通悦灵也会得到修正。

Iris 的 Ghost 可选程序在主体和持剑绘制后复制本帧深度。一个 2×2 导数分组内所有实际覆盖的片元都严格落在已有表面后方时，整组提前丢弃；其余继续执行光影包程序。保留从远到近的顺序、原生 Alpha、颜色附件和深度写入。它减少执行完整着色逻辑的次数，入口调用数仍可能不变。全屏深度副本复用，1080p 下每像素 4 字节时约 7.9 MiB，8 字节时约 15.8 MiB。尺寸或格式改变时重建，程序释放时回收。

编译时检查子组能力和源码，遇到自定义深度、潜在副作用、几何或曲面阶段、可选编译失败等情况保留原程序。只接受常规 LESS / LEQUAL、单采样的受支持深度纹理；运行状态不符时关闭剔除。兼容时按最近一次完成的主视图 Ghost 风暴成员绘制数启用，门槛为 32,768（含）。不做运行时耗时比较。主视图在可见性筛选后从 Ghost 实例总数中扣除非风暴模型，利用首条 DrawArraysIndirect 指令的填充字保存结果。正常模式复用异步读回环，每次只复制 4 字节。未取得首个结果时使用原程序，跨越门槛可能延迟几帧。

数量扫描可追加 `'-PstormCounts=1024,4096,8192,16384,24576,32768,50000'` 和 `-PdrawSamples=36`，使用独立输出目录。RTX 4070 Laptop、1080p 的六包测试中，1,024 和 4,096 时两种布局的配对中位数均变慢。16,384 时密集布局的 BSL 和 Photon 已各省约 0.054 ms，但分散布局六包均变慢。32,768 时分散布局 Photon 省 0.070 ms、Solas 省 0.038 ms，其他四包仍慢 0.011–0.023 ms。固定门槛兼顾两种布局，各包的盈亏点仍受分辨率和遮挡影响。

在上节 Gradle 命令增加 `-PstormGhost`，改用独立的 `-PbenchmarkOutput=build/benchmarks/storm-ghost-final`。该模式逐字节验证 mip 图集，对两种深度函数逐位比较 8 个颜色附件和深度，拒绝反向深度。各包目录的 spread.csv、dense.csv 保存包含复制开销的 Ghost 纳秒计时，只有表头代表该包未应用优化。用 `python scripts/particles/summarize_storm_ghost.py build/benchmarks/storm-ghost-final` 汇总。离屏基准直接强制比较两条路径，客户端会额外计入切换程序和恢复状态的成本。

### P1 实体叠色传输

合并顶点程序的受伤和死亡叠色只输出透明黑或红色。保留 R 和 A 两个独立的透视插值分量，在片元入口将 G、B 恢复为零。由原包继续计算颜色、阴影、材质编码和 Alpha 裁剪。该接口也用于共用同一程序的非风暴模型。匹配已验证包的源码指纹，并检查有效顶点与片元声明、赋值及阶段。条件不符或编译失败时保留原接口。P0 的 Ghost 门槛和 mip 策略保持不变。

本轮还测试了带原生裁剪的深度预绘制，随后用 EQUAL 着色。BSL、Complementary、Photon 的等深覆盖结果发生变化，因此未启用。阴影循环展开未显示稳定收益，Photon 法线提前打包在密集场景有回退，均保留原包实现。

```powershell
.\gradlew.bat --offline --no-configuration-cache -I scripts/particles/validation.init.gradle benchmarkShaderEfficiencyGpu -PstormFragments -PstormP1 -PbenchmarkOutput=build/benchmarks/storm-p1-final '-PmodelDrawPack=Bliss,BSL,Complementary,iterationT,photon,Sildur,Solas,Sundial,IterationRP' -PdrawSamples=96
python scripts/particles/summarize_storm_p1.py build/benchmarks/storm-p1-final
```

P0 与 P1 使用相同的修正图集和 Ghost 路径。沿用上文离屏场景，先预热 10 对，再按随机 AB 或 BA 及其反序成组测量。GPU 时间戳覆盖主体、持剑、Ghost 和适用时的深度复制，清屏与读回位于计时区间外。对发生变更的程序，比较 8 个颜色附件及深度的每个 32 位字，覆盖 LESS、LEQUAL 与混合受伤状态，另测适用时未启用深度剔除的 Ghost。差异触发断言。summary.csv 的 paired_ms 为每对 P0 减 P1 的中位数，paired_pct 除以 P0 中位数。各段分别取中位数，不能直接相加。applied=false 表示相同程序 A/A 对照。

RTX 4070 Laptop GPU、驱动 621.14，本轮 1,728 对样本。表中为配对节省量，负值表示耗时增加。IterationRP、iterationT、Sundial Lite 未改写，作为 A/A 对照。

| 光影包 | 展开 ms | 展开比例 | 密集 ms | 密集比例 |
|---|---:|---:|---:|---:|
| Solas 3.8 | 0.2099 | 5.58% | 0.0205 | 1.1% |
| BSL 10.1.1 | 0.1859 | 1.77% | 0.0947 | 4.35% |
| Bliss 2.1.2 | 0.0594 | 2.12% | 0.0809 | 4.31% |
| Photon 1.4 | 0.0927 | 1.7% | -0.0041 | -0.23% |
| Sildur Vibrant 2.02 Extreme | 0.0814 | 3.15% | 0.0768 | 3.91% |
| Complementary Unbound 5.9.3 | 0.1485 | 3.66% | 0.1004 | 4.63% |

Photon 密集场景 96 对只有 7 对变快，保留该路径是基于展开时的收益更大。BSL 展开场景波动较大，96 对中 70 对变快。数据仅反映该离屏条件下的实体绘制耗时。

### P1 后续实验与当时的默认值

验收关注最终画面的可感知变化，允许浮点误差和等深覆盖顺序变化。上节 P1 双分量平滑插值作为本节基线。当前仅对 Complementary、Solas 和 Sildur 的下列版本将叠色改为一个 `flat float`。三角形顶点读取同一实例的受伤／死亡状态，片元恢复红色和 77/255 的 Alpha。共用程序的非风暴模型也应用此变更。其他光影包继续使用上节策略。

```powershell
.\gradlew.bat --offline --no-configuration-cache -I scripts/particles/validation.init.gradle benchmarkShaderEfficiencyGpu -PstormFragments -PstormP1 -PstormVariants -PbenchmarkOutput=build/benchmarks/variants-b '-PmodelDrawPack=Bliss,BSL,Complementary,photon,Sildur,Solas' -PdrawSamples=48
python scripts/particles/summarize_storm_variants.py build/benchmarks/variants-b
.\gradlew.bat --offline --no-configuration-cache -I scripts/particles/validation.init.gradle benchmarkShaderEfficiencyGpu -PstormFragments -PstormP1 -PstormVariants -PbenchmarkOutput=build/benchmarks/variants-hit -PstormHit '-PmodelDrawPack=BSL,Complementary,photon,Sildur,Solas' -PdrawSamples=96
python scripts/particles/summarize_storm_variants.py build/benchmarks/variants-hit
```

同一 RTX 4070 Laptop GPU，1080p、5 万成员、3125 把剑。预热 8 轮，每轮随机排列，GPU 时间包含主体、持剑、Ghost 和适用时的快照。每格为展开／密集两种布局的配对节省百分比，负值为回退。前两列各 48 轮，单标记列为 96 对独立复测，Bliss 仅列 48 轮初筛。

| 光影包 | 主体预绘制 basePre | 多项 flat | 单标记 hit |
|---|---:|---:|---:|
| Complementary Unbound 5.9.3 | -15.13 / -44.74 | -0.64 / -0.10 | 2.23 / 0.89 |
| Solas 3.8 | -20.47 / -53.25 | -0.37 / -0.06 | 1.41 / 0.39 |
| Sildur Vibrant 2.02 Extreme | -46.05 / -62.08 | 0.04 / -0.05 | 0.62 / 0.71 |
| BSL 10.1.1 | 0.18 / -44.34 | 0.57 / -0.20 | -0.50 / 0.39 |
| Photon 1.4 | -5.25 / -37.10 | -0.13 / 0.00 | 1.26 / -0.23 |
| Bliss 2.1.2 | -45.95 / -64.99 | 0.13 / -0.28 | 0.02 / -0.28 |

basePre 沿用原生裁剪、屏蔽颜色写入，再以 EQUAL 绘制主体。原主体已近到远提交，两次几何处理和裁剪的成本较高。flat 修改叠色、匹配的染色、独立光照坐标和 BSL 方向向量。face 在此基础上将匹配的 vec3/vec4 normal 改为 flat，BSL 展开节省 1.22%，其他包没有同样趋势。flatPre 组合多项 flat 与预绘制。各变体明细见各次输出的 summary.csv。

每个布局横移 6 帧，后 3 帧交替实例受伤。统计颜色附件 0 任一通道绝对差超过 1/255 的像素占双方深度覆盖并集的比例。动态指标对两帧的有符号差值做差，排除切换受伤状态的帧对。预绘制有约 0.018% 至 0.069% 的覆盖像素超线，Photon 还出现深度差异。三个默认启用的单标记版本均无超线像素或深度差异，动态指标也为零。复核混合受伤状态下 LESS 和 LEQUAL 的 8 个颜色附件及深度，三个版本最大通道偏差低于 0.000001。附件可能含打包数据，阈值只用于排查，动态指标无法衡量原有闪烁。实机的 TAA、色调映射及最终观感仍需单独验证。

### P2 主体排序与取消 MODEL 染色

风暴成员与普通 MODEL 不再读取发射器颜色关键帧或乘以粒子 RGB。材质使用原纹理，保留透明度、受伤与死亡叠色。原先自定义染色的普通模型会恢复原色。非 MODEL 仍使用原有颜色数据，共享缓冲布局不变。无光影路径移除 vColor。光影包路径在六个已验证的包中将白色材质输入替换为常量，只传递一个 flat 受伤标记。其他包仍通过原接口接收白色或受伤近似色。

BSL 10.1.1 与 Photon 1.4 在异步可见风暴成员计数达到 32768 时，对主视图的 MODEL 主体列表每 1024 项按视空间投影位置排序，同格按原序排列。该门槛沿用 Ghost 的测量值，未单独拟合。计算着色器复用基数排序后的临时缓冲，不改动发布列表、持剑、Ghost 或投影阴影。混合开启或写片元深度时主体沿用原顺序。共享主体列表里的普通模型也会参与局部重排。

```powershell
.\gradlew.bat --offline --no-configuration-cache -I scripts/particles/validation.init.gradle benchmarkShaderEfficiencyGpu -PstormFragments -PstormP1 -PstormVariants -PstormP2 -PbenchmarkOutput=build/benchmarks/p2-white '-PmodelDrawPack=Bliss,BSL,Complementary,photon,Sildur,Solas,iterationT,IterationRP,Sundial' -PdrawSamples=96
python scripts/particles/summarize_storm_variants.py build/benchmarks/p2-white
```

RTX 4070 Laptop GPU，1920×1080，5 万成员和 3125 把剑。以白色输入恢复 P1 的颜色计算及各包原有插值，候选为 P2。每种布局先预热 8 对，随后按随机 AB 或 BA 及反序测量 96 对。计时包括主体、持剑、Ghost、适用的深度复制与 GPU 分块排序。表中为每对节省量的中位数及其占基线中位耗时的比例。该数据无法直接换算整帧 FPS。

| 光影包 | 展开节省 ms | 展开比例 | 密集节省 ms | 密集比例 |
|---|---:|---:|---:|---:|
| BSL 10.1.1 | 3.5528 | 34.98% | 0.2007 | 9.59% |
| Photon 1.4 | 1.1203 | 16.87% | 0.0456 | 2.53% |
| Sildur Vibrant 2.02 Extreme | 0.2120 | 8.50% | 0.2099 | 11.26% |
| Complementary Unbound 5.9.3 | 0.2806 | 6.90% | 0.2591 | 12.53% |
| Solas 3.8 | 0.2248 | 6.63% | 0.1311 | 7.17% |
| Bliss 2.1.2 | 0.1638 | 5.55% | 0.2365 | 13.00% |
| IterationRP 0.8.31 | 0.0671 | 3.14% | 0.0696 | 5.36% |
| Sundial Lite 1.2.0 | 0.0451 | 1.79% | 0.0256 | 1.90% |
| iterationT 3.2.0 | 0.0317 | 1.31% | 0.0358 | 2.14% |

展开场景中 Sundial、Bliss 与 iterationT 的配对节省量下四分位为负，小幅收益有波动。重排校验覆盖每个实例索引、动画槽及分块边界。每个包、每种布局的 6 帧横移测试均未发现深度变化。颜色附件 0 按任一通道绝对差大于 1/255 计，BSL 和 Photon 每帧最多 4 个像素超线，其余包为零。个别等深像素可能出现较大颜色差异。该指标无法代替实机后处理、TAA 和运动观感验收。

### P2 去染色后的主体排序独立测试

**保留 BSL 10.1.1 与 Photon 1.4 白名单、32,768 门槛和 1,024 项行优先排序。** 单凭成员数无法排除密集布局的回退。以上 P1 到 P2 的总收益包括取消染色等改动，不能全部归因于排序。

基线和候选共享同一组 P2 着色程序。基线关闭主体局部排序，候选绕过排序白名单和数量门槛，Ghost 的 32,768 门槛仍生效。每 16 个成员带一把剑。计时包含直接派发计算、屏障、主体、持剑和 Ghost，适用时包含深度复制。测试按实际成员数向上取整派发，实机复用间接派发命令，可能有额外空工作组。分组指连续深度序列的长度，每工作组固定 256 个 GPU 线程。分块以视空间 xy / -z 乘以参数 S 后向下取整，S 为 4、16、64，分别对应 16²、64²、256² 网格，屏幕实际覆盖的格数随视场角变化。格内保留原始顺序。

在 RTX 4070 Laptop、621.14 驱动、1920×1080 上使用相同的离屏场景与模拟阴影资源。每轮随机排列全部模式，下一轮反向，轮内共享一次无排序基线。节省率为配对耗时差的中位数除以基线耗时中位数。正值表示提速，小幅差异易受噪声影响。结果仅覆盖上述绘制段。

#### 30 组参数初筛

每场景预热 2 轮、记录 10 轮，9 包 × 2 布局 × 4 档人数 × 30 组参数。各人数下，单一参数能同时提速的场景最多分别为 2、3、5、5 个（共 18 个）。即使为每档人数单独选最能控制回退的参数，最差场景仍分别慢 4.09%、1.62%、1.34%、1.17%。1,080 个密集布局对照中仅 4 个中位数为正，没有一个配对节省量的下四分位为正。

下表按分组汇总 32,768、50,000、100,000 三档，跨粒度与两种遍历顺序取节省率中位数。每格为分散 / 密集，单位为 %。九包列对各测试场景等权取中位数。

| 每组成员 | BSL | Photon | 九包 |
|---:|---:|---:|---:|
| 256 | +13.15 / −0.71 | +2.94 / −1.02 | −0.81 / −0.78 |
| 512 | +21.71 / −0.64 | +7.99 / −1.24 | −0.76 / −0.78 |
| 1,024 | +31.38 / −0.99 | +12.78 / −1.80 | −0.65 / −1.02 |
| 2,048 | +36.98 / −2.53 | +14.88 / −3.88 | −1.06 / −2.01 |
| 4,096 | +41.60 / −6.97 | +17.40 / −9.34 | −1.99 / −4.09 |

固定 1,024 项、行优先，按 S 从 4 到 64 的顺序，三档分散布局的中位收益在 BSL 为 33.75%、36.95%、34.23%，Photon 为 13.66%、13.12%、12.47%。九包分散布局中位数为 −0.55%、−0.99%、−0.78%。同分组同粒度直接配对比较 Morton 与行优先，1,080 个对照中 Morton 有 495 个更快，中位收益 0.00%，四分位区间为 −0.24% 至 +0.19%。BSL 分散场景的 Morton 中位回退为 3.88%。

#### 三组参数复测

每场景预热 8 轮、记录 40 轮。下表为强制开启现行 1,024 项、S=16、行优先相对无排序的节省率，单位为 %，每格为分散 / 密集。其余两组为 512 项 Morton 和 4,096 项行优先，均取 S=16。

| 光影包 | 8,192 | 32,768 | 50,000 | 100,000 |
|---|---:|---:|---:|---:|
| BSL | +40.98 / -5.21 | +37.02 / -1.46 | +35.93 / -0.86 | +32.06 / -0.42 |
| Photon | +14.01 / -4.38 | +13.62 / -2.24 | +12.44 / -1.86 | +9.45 / -1.11 |
| Complementary | -1.60 / -4.70 | +0.04 / -0.95 | -0.01 / -1.15 | -0.14 / -0.53 |
| Bliss | -4.21 / -5.37 | -1.15 / -1.64 | -1.18 / -1.02 | -1.69 / -0.66 |
| Sildur | -3.29 / -4.58 | -1.13 / -1.64 | -1.11 / -1.06 | -1.16 / -0.86 |
| Solas | -1.94 / -2.49 | -0.24 / -0.76 | -0.16 / -0.54 | -0.02 / -0.50 |
| Sundial | -4.39 / -5.48 | -1.52 / -1.69 | -1.55 / -1.15 | -1.01 / -0.52 |
| IterationRP | -5.92 / -6.50 | -1.99 / -1.83 | -1.50 / -1.32 | -1.31 / -0.98 |
| iterationT | -4.03 / -5.41 | -1.75 / -1.49 | -1.57 / -0.99 | -1.08 / -0.54 |

**512 项，S=16，Morton**

| 光影包 | 8,192 | 32,768 | 50,000 | 100,000 |
|---|---:|---:|---:|---:|
| BSL | +32.70 / -2.95 | +22.02 / -0.75 | +21.61 / -0.59 | +18.99 / -0.38 |
| Photon | +10.40 / -3.06 | +9.09 / -1.47 | +7.69 / -1.45 | +5.43 / -0.89 |
| Complementary | -1.11 / -2.74 | +0.21 / -0.75 | +0.07 / -0.82 | -0.12 / -0.53 |
| Bliss | -2.76 / -3.22 | -0.78 / -0.96 | -1.02 / -0.70 | -1.10 / -0.71 |
| Sildur | -2.36 / -3.52 | -1.00 / -1.37 | -0.96 / -1.03 | -0.96 / -0.85 |
| Solas | -1.23 / -1.24 | -0.20 / -0.68 | -0.37 / -0.54 | -0.31 / -0.77 |
| Sundial | -3.29 / -3.91 | -1.28 / -1.13 | -1.46 / -0.84 | -1.01 / -0.64 |
| IterationRP | -4.51 / -3.97 | -1.68 / -1.22 | -1.26 / -0.99 | -1.42 / -0.94 |
| iterationT | -3.02 / -3.72 | -1.19 / -1.02 | -1.25 / -0.75 | -0.93 / -0.50 |

**4,096 项，S=16，行优先**

| 光影包 | 8,192 | 32,768 | 50,000 | 100,000 |
|---|---:|---:|---:|---:|
| BSL | +45.74 / -14.95 | +44.49 / -10.86 | +43.78 / -6.91 | +39.66 / -3.00 |
| Photon | +12.00 / -22.10 | +17.21 / -15.39 | +16.97 / -9.10 | +13.43 / -4.43 |
| Complementary | -6.91 / -18.67 | -1.70 / -7.54 | -1.04 / -4.77 | -1.01 / -2.17 |
| Bliss | -10.10 / -15.74 | -3.68 / -7.13 | -2.77 / -4.03 | -2.06 / -1.71 |
| Sildur | -9.02 / -14.09 | -3.43 / -4.52 | -3.05 / -2.82 | -1.86 / -1.67 |
| Solas | -7.30 / -14.43 | -1.92 / -6.83 | -0.90 / -4.28 | -0.25 / -2.10 |
| Sundial | -11.34 / -18.39 | -4.84 / -6.83 | -3.32 / -4.14 | -1.98 / -1.87 |
| IterationRP | -14.55 / -18.41 | -6.12 / -7.34 | -3.69 / -4.51 | -2.29 / -2.22 |
| iterationT | -8.84 / -14.53 | -4.53 / -4.28 | -3.11 / -2.77 | -1.94 / -1.42 |

5 万成员分散时，现行参数在 BSL 和 Photon 分别节省 3.900 和 0.663 ms，密集时增加 0.016 和 0.035 ms。换成 4,096 项，分散时节省 4.752 和 0.904 ms，密集时增加 0.132 和 0.170 ms。其他七包没有稳定收益。8,192 成员的 BSL 和 Photon 虽已在分散布局提速，密集布局回退约 4–5%，因此未下调门槛。现有门槛是折中值，未证明是全场景最优值。

三组参数分别覆盖九包、两种布局、四档数量，每场景 6 帧横移并切换受伤状态，共 1,296 帧候选对照，深度逐像素一致。颜色附件 0 任一通道差异超过 1/255 的像素每帧最多 7 个，现行参数最多 6 个，帧间差异变化超过该阈值的像素最多 13 个（排除受伤切换）。个别像素色差较大，离屏结果无法确认实机后处理与 TAA 下完全无感。

#### 复现排序测试

```powershell
$common = @('--offline','--no-configuration-cache','-I','scripts/particles/validation.init.gradle','benchmarkShaderEfficiencyGpu','-PstormFragments','-PstormP1','-PstormVariants','-PstormP2','-PstormCounts=8192,32768,50000,100000','-PmodelDrawPack=Bliss,BSL,Complementary,photon,Sildur,Solas,iterationT,IterationRP,Sundial')
.\gradlew.bat @common -PstormTiles=grid -PdrawSamples=10 -PbenchmarkOutput=build/benchmarks/tiles-grid2
python scripts/particles/summarize_storm_tiles.py build/benchmarks/tiles-grid2
.\gradlew.bat @common '-PstormTiles=1024-16-row,512-16-z,4096-16-row' -PdrawSamples=40 -PbenchmarkOutput=build/benchmarks/tiles-confirm
python scripts/particles/summarize_storm_tiles.py build/benchmarks/tiles-confirm
```

每个输出目录的 `summary.csv` 提供毫秒数、节省率、胜出轮数和配对节省量四分位数。`vs_row_pct` 与同分组同粒度的行优先直接比较，`vs_p2_pct` 与强制开启现行参数直接比较。初筛只检查实例、动画槽与分组边界，显式指定参数的复测还会输出运动帧指标。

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
