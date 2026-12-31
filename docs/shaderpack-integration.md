# 通用光影集成与风暴视觉探针

本页记录生产的能力检测、原生合成与回退。[裂口／天空／传送](allay-storm-rift.md)、[LOD](allay-storm-lod.md)和 [MODEL 阴影](particle-shadow-quality.md)各自维护完整契约。

## 会话与能力

名称、版本只作诊断／样本标签，不参与运行时适配选择。`ShaderPackSession`在Iris加载包时读取shader文本（包括frag／vert／geom等库阶段），建立完整路径清单、摘要及整组补丁计划。新加载、同名更新与选项重载产生新会话；pipeline／尺寸变化更新运行代次。绘制期间不读取shader或旁边的选项txt文件。

`ActivePackOptions`读取Iris已解析的有效选项与默认值，不把未保存的选项直接当作关闭。MODEL、包裹、Hex原生编译器同时检查会话代次，保留已有program解析、fragment、混合指令、geometry／tessellation路径。

`PackCapabilities`按源码契约确认能力，`WorldEffectPass`分离条件、更新和绘制，`IrisWorldEffects`统一调度雾、晶洞飞行与冲击、视觉探针。同一主帧每项至多更新和合成一次，阴影与 CMI 天空目标视角跳过这些效果。各能力独立预检：原生场景、RAW层、裂口、云密度、XeSS、DLSS、阴影畸变、阴影接收与选项绑定各自报告命中、原因或失败锚点；不再由单一整包族身份同时门禁全部能力。`ShaderPackCoverage`汇总逐项覆盖状态，写入会话状态报告与样本覆盖矩阵。

晶洞飞行和冲击共用 `geode_impact` 合成通道，按中心到相机的距离从近到远合成辐射和透射率。两者各保留两个模拟名额，另允许一个被替换的冲击在最低阶段淡出，最长 1.5 秒。飞行体积在随动坐标中求解，气体网格长宽高比为 2∶1∶1，速度和压力的各轴分辨率减半。飞行每秒推进 60 步，每帧至多追赶 3 步。温度、电离度、矿物蒸气和冷凝物使用 MacCormack 平流，速度使用半拉格朗日平流、涡量约束和压力投影。近远光场与相机步进共用发射率，场景深度截断视线。

真实 LAUNCH 由 Sable 绘制晶洞表面。客户端按 UUID 从已就绪的 sublevel 读取方块，按服务端晶洞规则将非空气、非液体方块各记为一个完整固体体素。局部占用纹理保留空腔和孔洞。GPU 分三轴计算到方块表面的距离场。平移和自转只更新坐标变换，方块编辑或范围变化才重新采集。旋转中心先在双精度下减去存储区原点，再传给 GPU。

气体和速度回溯按方块边界逐格检查。散度计算同时记录压力网格六个相邻方向的阻挡情况，包括两个空气采样点之间的薄壁。压力迭代和投影复用这些结果，壁面法向速度随自转变化。迎风面可见性和表面距离共同控制鞘套、烧蚀与碎屑发射。主光沿射线检查方块遮挡，近远光场在固体内衰减。流体分辨率受画质设置影响，细小开口在低画质下可能无法分辨。独立预览使用合成紫晶球的 257 个方块，共用上述求解器。

IMPACT 沿用同一攻击最后有效的体素、矿物、姿态、速度和角速度。GPU 在新域内反查飞行气体和速度，扣除风洞来流，按空间重叠范围淡出原尾流。没有有效飞行快照时按事件半径缩放预览球。接触面向外的崩解按方块逐个释放气体，灼热破片从实际外壳采样，沿扫过的路径向同一三维流体写入热量、矿物蒸气和烟尘。入水时将继承的气体转为蒸气并关闭火花、破片与地面火光。

服务端命中和预览共用 `GeodeImpactProfile`。模拟域立方体边长固定为烟尘半径决定的最小盒体；向下深度在不挤压烟柱封顶与顶部边缘淡出的前提下，最多覆盖破坏半径的 1.05 倍，更深的破坏区不纳入冲击模拟域。真实破片模型由客户端方块渲染器写入场景深度。按来源 UUID 匹配后，客户端将实体插值扫过的线段追加到破片缓冲，直接注入矿物蒸气、电离和烟尘。每个空间分块的低 31 位标记破片，最高位标记气体。相机步进只与视觉碎屑求交，真实方块不会二次积分或绘制。飞出模拟域后改用少量火星和余烟。

冲击按可见外壳半径与威力确定世界空间范围，在边长 24 的归一化立方体内求解。碰撞使用同一世界范围，地形变化时分阶段限频更新。陆地效果持续 12 到 20 秒。MED 起始为 192³、60 Hz，3.6 秒转为 128³、30 Hz，6 秒转为 96³、20 Hz，10 秒后为 96³、15 Hz。改变网格时在 GPU 上重采样气体和速度，保持世界范围不变。同尺寸的并发冲击串行复用平流临时纹理。

## 合成与失败恢复

| 路径 | 条件与行为 |
| --- | --- |
| 原生场景 | 校验实际composite读取的场景缓冲与颜色编码，在包的曝光／Bloom／tonemap之前合成 |
| 原生透明层 | 校验覆盖率／存储比例及曝光texel后使用对应层 |
| 原生HDR | 校验场景格式、曝光公式及LUT覆盖后，只转换新增发光 |
| 原生线性辐射 | 校验可写线性场景附件后，在目标后处理前直接混合 |
| 原生curve/raw | 整组RAW层补丁成立，且额外附件未占用时使用独立层 |
| 基础显示 | 原生契约不明或强制 baseline 时，在 AFTER_LEVEL 后、手部之前使用主画面与有效深度 |
| 无光影 | 使用 CMI 自有的世界合成和局部晶洞 Bloom |

线性场景使用预乘混合，其他编码只在效果覆盖区域通过 `SceneColorCopy` 复制场景色。绘制保存／恢复framebuffer、program、VAO、viewport、混合／深度／裁剪、颜色／深度写入、纹理和sampler状态；各附件独立的混合开关、函数、方程与颜色写入掩码也逐项恢复。使用自有sampler，不修改包拥有的深度纹理比较状态。相机参数取自主视角已捕获矩阵并通过专用uniform上传。世界效果使用 CMI 自有着色器、全屏三角形和 sampler。

低分辨率目标不被冒充为完整场景，原生目标不可用时本帧尝试基础路径。未知／歧义阴影畸变与确认无畸变分开处理；缺少必要参数时不猜系数。当前样本中 Photon、Complementary、BSL、Solas、Bliss、iterationT、Sundial 与 Sildur 均由源码契约识别（Sildur 与 Bliss 共用对数模式 3，读取有效 Nearshadowplane／Farshadowplane／shadowDistance 选项），IterationRP 使用包内 RTW warp；彩色透明阴影只在相应契约、选项和资源均成立时启用。

基础显示保证可验证的效果可见性，不宣称参与包原生Bloom或TAA。colortex编号与纹理单元不同；源码清单支持16以上的逻辑编号，额外附件需检查原始源码与DRAWBUFFERS／RENDERTARGETS的占用。

候选加载失败至多重试一次未修改包；pipeline编译失败将重试排到事件循环，避免递归构造。用户关闭shader不触发恢复重载。

## RAW 层候选

`RawLayerPatchPlan`只处理曲线编码包（iterationT）在 `composite.fsh` 中注入的雾与探针层：整组结构通过且存在空闲 colortex 附件时才暴露源码修改；任一缺失／歧义返回空候选，原始zip／目录不写入。`validateShaderPackPatches`另确认雾与探针附件的格式、清除和透明黑清除色。

## 多版本与离线预检

裂口、云密度和DLSS配方按族支持多套版本／分支配方：同一族任一完整配方原子成功即可命中，多套同时成功则判为歧义回退。当前 `EXTRA_RECIPES` 已包含 Rethinking Voxels 的裂口／云密度分支（与 Complementary 共用 `complementary` 族，命中时报告 `[rethinking]`），原 Complementary 样本仍唯一命中默认配方。XeSS/DLSS的抖动序列、缩放选项、流体／雨滴／镜头warp、手部变形、固定texel与历史复制规则由 `XessFgContract` 数据携带，不再散落在枚举switch中。MODEL阴影接收由 `ReceiverRules` 组合正向光照／可见性函数声明识别；材质接口由 `MaterialRules` 校验实体程序的染色 varying 链，并从有效合并阶段的 `cmi_Tint` 赋值结构发现染色变量，不再按族查表；风摆能力仍保留结构标识数据表。`NativeSceneContract` 自带族归属，支持路径后缀唯一解析与同契约变体去重，不再由 `ShaderPackProfile` 的 id switch 映射族。

除原有场景契约外，源码级场景契约已覆盖 Rethinking Voxels（`rethinking-forward-power`，沿用 Complementary 族）、MakeUp（`makeup-linear`）、Kappa（`kappa-linear-grading`）、Vanilla Plus（`vanilla-plus-linear-grading`）、DrDestens（`drdestens-linear`）和 Super Duper Vanilla（`sdv-linear-tonemap`）。DrDestens 另已接入原生裂口（`deferred1.fsh` 标记、`lib/sky.glsl::getSky` 替换并抑制裂口内星空），MakeUp 已接入独立的云密度配方（`common/deferred_fragment.glsl` 主视图作用域与 `lib/volumetric_clouds.glsl` 逐样本密度，不依赖原生裂口）。Kappa 与 Vanilla Plus 的 `shadowmapWarp` 径向畸变（模式 7，`length(coord*scale)*bias + (1-bias)`）也已接入雾的阴影采样。前向阴影接收规则由 `ReceiverRules` 的源码结构规则携带（正向光照与可见性函数声明），`ShadowReceiverContract.adapt` 不再硬编码 BSL 的函数名；延迟阴影接收适配器仍未实现。这些新契约通过 Iris 预处理器／解析与驱动编译验证，但新族的其余裂口、云密度、DLSS／XeSS、原生阴影接收和材质接口仍有明确缺口，覆盖报告会逐项标明；新族尚未进行真实客户端画面验收。

场景契约支持同族多版本变体：`NativeSceneContract.resolve` 仅在全部命中契约属于同一族且共享相同世界语义（场景附件、gamma／alpha 编码、HDR／线性路径与 `WorldEffectContract`）时接受多命中，按 `Spec.priority` 高者选主契约并保留全部变体供 `ShaderPackSession` 在运行时按活动 composite 程序逐项匹配；同一族的变体若世界语义冲突或不同族同时命中，仍安全回退基础路径。当前 Complementary 的 Rethinking 场景契约具备更高优先级。

常用能力的识别由可组合的源码结构规则完成：`SourceView` 提供屏蔽注释后的文件视图、唯一文件定位、include 关系与复合入口推导，`StructureRule` 支持 `all`/`any`/`not`/`where`/`file`/`locate`/`entryOf`/`family` 等组合并把命名捕获在线程内传递给后续规则，缺失或歧义一律失败关闭；`SourceView` 按源码摘要缓存视图与单文件匹配结果。`SceneRules` 以规则组合识别原生场景契约，从命中源码推导缓冲编号、gamma、复合入口编号与依赖守卫；`ReceiverRules` 与 `MaterialRules` 识别前向阴影接收与实体染色链；`XessFgRules` 与手部变形 `HandRule` 识别帧生成身份与变形锚点；阴影畸变各约定同样以 `StructureRule` 组合声明检测和参数绑定。`ShaderPackCatalog` 只保留每族的稳定识别谓词、选项绑定与风摆元数据；`ShaderPackFamily`、`ShadowReceiverContract`、`StormMaterialInputs`、`FeatherLeafSway` 与 `PackOptionBindings` 委托相应规则或目录，不再各自维护映射。裂口、云密度、DLSS 等具体算法配方仍按族键值留在对应能力模块中；DLSS 配方枚举顺序由 `XessFgRules.identities()` 提供。阴影畸变约定通过自身的 `family()` 声明归属族，`ShaderPackProfile` 不再按具体类做 `instanceof` 映射。

任意候选包可在启动客户端前用离线预检查看逐能力命中、缺口与失败锚点；传入目录会扫描其中全部 `.zip`，并输出批量矩阵：

```powershell
.\gradlew.bat preflightShaderPack -PshaderPack="run/shaderpacks/<pack>.zip" --offline --no-configuration-cache -I scripts/particles/validation.init.gradle
.\gradlew.bat preflightShaderPack -PshaderPacks="run/shaderpacks" -PpreflightReport="build/reports/shaderpack/preflight-batch.md" --offline --no-configuration-cache -I scripts/particles/validation.init.gradle
```

## 视觉帧与命令

`StormVisualFrame`只在粒子GPU成功提交之后发布身份、主帧／GPU代次、中心、半径、积分相位和时间；失败候选不发布，换世界／关闭清理。不改变风暴运动、攻击或网络。

探针只在客户端本地使用，默认关闭，无网络包／存档记录：

```text
/cmi particle shaderpack probe on
/cmi particle shaderpack probe mode auto
/cmi particle shaderpack probe mode baseline
/cmi particle shaderpack status
/cmi particle shaderpack probe off
```

开启时捕获固定锚点：优先取当前已提交风暴中心XZ，否则取玩家XZ；高度为建筑上限+64与相机高度+64中的较大值。青色细环半径24格，绿色指示+Z、红色指示+X。移动相机应产生视差，实心地形应遮挡环，暂停保持脉冲相位。

`mode baseline`将同一调度器的雾／探针一起切至基础路径进行比较；`auto`恢复能力选择。它不修改包选项或MODEL原生路径。换维度关闭探针，F3+T重建合成资源。

`status`报告会话／源码摘要、能力路径、逐能力覆盖与失败锚点、每项效果路径与原因、CPU更新时间及最近完成的逐项GPU复制+绘制时间，并显示MODEL、包裹和Hex状态。原生失败后基础路径成功仍保留失败原因，编译失败恢复原包也明确报告；路径变化写入日志，无源效果标为inactive。GPU数值不是整帧耗时或全部效果之和。

## 样本中的原生世界路径

下面是固定样本的原生场景合成路径，不是按包名硬套的白名单。包版本、选项、源码或场景附件改变后，以当前诊断和验证为准。

| 验证样本 | auto原生路径 | 场景附件 | 注入时的颜色契约 |
| --- | --- | --- | --- |
| Photon v1.4 | SCENE | colortex0 | 线性场景；随后进入blend-layers／fog及后处理 |
| Complementary Unbound r5.9.3 | SCENE | colortex0 | composite1的2.2次幂解码之前，按相同编码回写 |
| BSL v10.1.1 | SCENE | colortex0 | ALPHA_BLEND=0时平方／平方根编码；=1时线性，读取Iris有效选项 |
| Sildur’s Vibrant v2.02 Extreme | SCENE | colortex4 | 当前样本的deferred1／composite1使用附件4，2.2次幂编码；不照搬历史默认0 |
| Solas V3.8 | SCENE | colortex0 | gbuffersLighting编码与composite解码对应的2.2次幂编码 |
| Sundial Lite v1.2.0 | HDR | colortex3 | 线性HDR；沿用0.2与EXPOSURE_VALUE、RGB16 LUT覆盖下的曝光补偿 |
| Iteration-RP | LINEAR_BLEND | colortex6 | 匹配有效线性辐射程序；不复用 iterationT 的 RAW 契约 |

Bliss继续使用TRANSLUCENT，iterationT继续使用RAW，两条已验收路径的合成公式保留。雾和探针共用原生场景编码参数；baseline与原生线性／透明／raw路径取gamma=1。只在雾实际覆盖处在线性光中叠加，保持原场景alpha。未知包仍可安全降级，不能仅凭名称强制写某个buffer。

`NativeSceneContract`通过 `SceneRules` 的完整路径和读写／编码结构规则识别，不匹配包名或精确版本；场景缓冲、gamma、复合入口和规格要求均由命中结构推导。世界合成的曝光缓冲／texel／存储比例／补偿参数、线性路径辐亮度与发射比例、阴影畸变的余量／深度／曲线参数均由契约携带并作为uniform传入，不写死在路径枚举或着色器分支中。MODEL阴影接收与材质接口按源码结构识别，无关文件或小版本变动不会失效；源码结构漂移、冲突或无法判定时回到未知并保留原因。首次观察pipeline时，`ShaderPackSession`还检查当前维度ProgramSet中的有效composite、sampler2D和目标声明；结果按pipeline／尺寸代次缓存，不逐帧扫描源码。`native-program`与效果reason显示生效program、附件和gamma，条件程序缺席或源码契约改变时报告具体降级原因。

Photon同名colortex0另有3D噪声绑定，必须区分sampler2D场景与sampler3D自定义纹理；运行时只拒绝覆盖场景的2D绑定。Sundial的格式指令在注释中，按Iris资源指令保留，不能先删除注释再识别。清单现在沿include关系读取shaders.settings等任意后缀文本，避免漏掉当前Sildur选项。

## 九种本地样本与自动验证

`validateShaderPackSamples` 扫描 `run/shaderpacks`，要求按源码检测覆盖九种当前样本族。重命名、重复 ZIP 或无关的包不能补足缺失样本。普通构建不依赖第三方光影包，样本不会进入分发 JAR。目录中额外安装的包（包括本地补充的新版本和 Rethinking Voxels、MakeUp、Kappa、Vanilla Plus、DrDestens、Super Duper Vanilla 样本）不满足固定九族覆盖，但会逐个执行安全预检并写入 `capability-coverage.md` 与 `additional-packs.md`；已知新样本另校验场景契约、族和命中的能力，其余额外包只报告覆盖与缺口。新版本样本 BSL v10.1.10、Complementary Unbound r5.10.1、Sildur’s Vibrant v2.03、Solas V3.10 仍命中各自原有场景／裂口／云密度／DLSS／XeSS 契约。

| 样本标签 | 验证重点 |
| --- | --- |
| Complementary Unbound r5.9.3 | 原生场景forward-power、18／19附件引用、欧氏阴影畸变 |
| Photon v1.4 | 原生场景layered-linear、16号附件引用、四次阴影畸变 |
| Bliss v2.1.2 Chocapic13 edit | 透明层／曝光、对数阴影畸变 |
| BSL v10.1.1 | ALPHA_BLEND选项、16号附件引用、欧氏阴影畸变 |
| iterationT 3.2.0 | 整组RAW层补丁、geometry源码、线性余量阴影畸变 |
| Sildur’s Vibrant v2.02 Extreme | 无compute管线与基础能力识别、Nearshadowplane对数畸变 |
| Solas V3.8 | 原生场景forward-lighting-power、未知增强降级、欧氏阴影畸变 |
| Sundial Lite v1.2.0 | 实际HDR／曝光／LUT关系，不凭名称套用 |
| Iteration-RP | 独立源签名与线性辐射附件；不用 iterationT 的 RAW 路径 |

矩阵比较重命名副本和解压目录的摘要／补丁等价性，输出 `build/reports/shaderpack/source-matrix.md`，并输出逐能力覆盖与失败原因 `capability-coverage.md`；任一配方依赖的编辑源缺失都应使对应候选失效。报告包含源码摘要、RAW层候选结果、世界路径及附件引用，不代表真实pipeline已编译或画面已验收。

```powershell
.\gradlew.bat test validateShaderPackSamples check build --offline --no-configuration-cache
.\gradlew.bat validateWorldEffectsGpu validateSceneFrameGpu validateParticleProgramsGpu validateModelShadowIrisGpu validatePackageIrisGpu validateHexSharedIrisGpu --offline --no-configuration-cache -I scripts/particles/validation.init.gradle
.\gradlew.bat validateShaderPackPatches --offline --no-configuration-cache -I scripts/particles/validation.init.gradle
.\gradlew.bat preflightShaderPack -PshaderPacks="run/shaderpacks" -PpreflightReport="build/reports/shaderpack/preflight-batch.md" --offline --no-configuration-cache -I scripts/particles/validation.init.gradle
```

源码矩阵与各 GPU 夹具的样本清单不一定相同：后者以各自夹具写明的测试输入为准。这些任务分别检查源码矩阵、原生着色器解析、隐藏窗口实际着色器执行及绑定恢复，不等于真实客户端最终画面。JVM/GPU 断言数量和耗时取本次日志；第三方包、可选驱动和 GPU 不可用时不得记为通过。

## 客户端复验

1. 分别检查无 Iris、Iris 无包、各已准备样本。记录包版本、有效选项、状态上报及降级原因。
2. 开探针仰望细环并移动／暂停。比较 auto 与 baseline 的视差、方向、遮挡、曝光、HUD 和重复绘制。
3. 检查雾、晶洞、MODEL 身体和持物。MODEL 投影和接收独立开关；某包保持原生接收不意味着已实现免接收。
4. 切包、同名替换、F3+T、缩放和换维度。查明实际使用的合成程序、有效附件及失败恢复，不能仅凭包名认定兼容。

历史八包实机记录只对应当时样本及选项；不能推广到所有曝光和选项组合，也不覆盖新版或多人／载具的完整客户端场景。
