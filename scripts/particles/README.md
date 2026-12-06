# Particle GPU tools

当前引擎、性能验证和安装回退分别见 [引擎](../../docs/particle-engine-dev.md)、[验证](../../docs/particle-engine-performance.md)、[安装](../../docs/particle-engine-install.md)。

```powershell
python scripts/particles/particle_tool.py verify
python scripts/particles/particle_tool.py verify --gl-only
python scripts/particles/particle_tool.py verify --suite DomeGatherGpuValidation --suite ModelShadowGpuValidation
python scripts/particles/particle_tool.py replay --capture <完整命令捕获目录>
python scripts/particles/particle_tool.py bench --a <基线捕获目录> --b <候选捕获目录>
python scripts/particles/particle_tool.py frames --manifest <成对采集清单.json>
python scripts/particles/particle_tool.py analyze --a <三份CSV> --aa <三份CSV> --b <三份CSV>
python -m unittest discover -s scripts/particles -p 'test_*.py'
python scripts/particles/particle_tool.py package
python scripts/particles/particle_tool.py topology --seconds 900 --members 65536
python scripts/particles/particle_tool.py lifecycle --capture <spatial.csv> --require-drained
powershell -File scripts/particles/build_optix.ps1
powershell -File scripts/particles/build_dxr.ps1 -Publish
```

GPU 夹具使用隐藏 GLFW 窗口，不启动 Minecraft；顺序运行，避免互相干扰计时。
`gpu.init.gradle` 提供主 GPU 核验、回放、拓扑和普通发行包入口；
`validation.init.gradle` 提供额外的物流、Hex、阴影和光影夹具，依赖外部光影 ZIP
或冻结输入的夹具不属于干净 checkout 的基础验证。原版 Rift 着色器验证优先使用
当前运行 classpath；如缺失原版资源，以 `-PvanillaResourceRoot=<当前客户端提取目录>`
提供包含 `assets/minecraft/` 的目录。

`package` 构建与检查 `build/libs/` 的普通分发 JAR，不生成独立候选／回退安装包。
`topology` 是固定输入查询控制实验，`--capture` 只分析已有证据。
`frames` 接受 `common`（构建）、`simulation`（实际 GL/OptiX/DXR）或
`casting`（MODEL 投影开关）对照；旧 RT 相机／光源剔除数据不能用于当前帧门槛。
离屏计时不能换算客户端 FPS。原生模拟选择、回退和主视图深度规则见
[当前 Storm 路径](../../docs/rt-single-step-status.md)。

普通 Gradle 构建使用已发布原生模块，无需原生 SDK。以上 PowerShell 原生构建命令只用于
Windows 开发者重新编译模块；OptiX 脚本发布构建产物，DXR 默认只构建，`-Publish` 才发布。
历史快照和第三方实验输入见[冻结基线](baselines.md)。
