# MODEL 投影与接收阴影

## 开关与回退

- `allayStorm.shaderPackShadowCasting` 默认 `true`：活动光影包、当前显示发布、ALLAY 图集和兼容的 Iris 专用阴影程序有效时绘制 MODEL 投影。关闭后跳过整个 MODEL 阴影准备与绘制，不改变主画面、模拟或包裹阴影。风暴和普通 MODEL 使用同一机制，包含符合条件的持物；羽毛与远景 LOD 不投影。
- `particles.receiveShadows` 默认 `true`，与是否投影独立。`false` 请求原生免接收变体；仅符合已知源码及有效程序契约的变体生效，失败时保留原生合并和接收，不能将关闭请求当作所有包均已生效。用 `/cmi particle shaderpack status` 查看实际结果。
- 两个开关由 `ModelShadowFrame` 在主帧边界锁存；变更使进行中的帧采集作废。旧 `shaderPackShadowQuality` 不迁移。没有 COARSE、RT 或 Hi-Z 阴影档位；历史决策见 [阴影实验](particle-shadow-completion.md)。

## 光源侧候选

`CMIPackEntityMergeHook.renderShadow` 使用与主绘制同代的模型发布、发射器、动画与插值时钟，但不复用主相机可见列表。`PackageShadowPolicy` 提取 Iris 的距离盒、最多 13 个 Advanced 平面和 SafeZone；SafeZone 与平面结果取并集，再受外层距离盒限制。未知视锥不误用主相机平面，`CullEverything` 直接结束。

`ModelShadowGpu` 通过 prepare／collect／finish 生成阴影间接命令；候选检查材质、原生实体距离、阴影视锥、尺寸和携物条件。绘制按主体裁剪、携物和半透明几何段提交，使用 Iris 阴影相机与包内阶段。失败仅跳过当前 MODEL 阴影，不把上一帧阴影冒充成当前帧，也不切换主绘制。主视图共享不透明深度不参与此筛选。

## 验证

```powershell
.\gradlew.bat test --tests '*ModelShadowFrameTest'
.\gradlew.bat -I scripts/particles/validation.init.gradle validateModelShadowGpu validateModelShadowIrisGpu validateModelPopulationGpu --no-configuration-cache
```

专用状态及收集器微基准分别输出 `shadow-state-samples.csv` 与 `shadow-collect-samples.csv`；不能相加为客户端整帧耗时。隐藏窗口检查不能代替实机。使用同一包版本、有效选项和场景，对照投影开／关、接收开／关，分别检查屏幕外投影者、风暴与普通 MODEL 混用、持物、切包、重载与换维度。性能检查同时看实例数、准备、绘制和整帧长尾；见[性能验证](particle-engine-performance.md)。
