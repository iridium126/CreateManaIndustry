# Allay Storm：同步与资源契约

注册入口为 `CreateManaIndustry.registerPayloads`：CMI 核心协议为 **37**；晶洞的 Frame／Ready 在该入口单独指定 **33**。网络协议与 [原生粒子 ABI](rt-single-step-status.md)无关。两端应使用同版模组并重启；F3+T 不更新 Java 类及原生模块。攻击规则见[行为与配置](allay-storm-ai.md)，测试见[验证入口](allay-storm-validation.md)。

## 所有权与身份

- 服务端 `AllayStormData`／`AllayStormManager` 持有风暴生命周期、生成、伤害、死亡、攻击预留和最终结算，不模拟全体成员位置。客户端 GPU 持有运动、碰撞与接触候选；指定 authority 负责已有的稀疏位置校正和攻击反馈。观察者落后或失去 authority 不得确认旧候选。
- 风暴 identity 为 dimension＋epoch，攻击另有稳定 ID 和名单 rank。槽位、GPU 行号和显示代次均不充当网络身份。STOP、重入、维度变更和槽位复用拒绝迟到消息，普通成员稳定身份贯穿攻击、死亡与归队。
- 存档保留中心、创建时间、种子、冻结增长定义、已生成数量、死亡和稀疏 HP，不保存逐成员 GPU 位置。缺失／非法增长字段使用有限的回退定义，避免恢复出 NaN 或倒退状态。
- [裂口](allay-storm-rift.md)和 [LOD](allay-storm-lod.md)有独立视觉流，不启动完整成员模拟、也不授予 authority。它们复用规范中心样本及显示时间线。

## 消息与完成

消息编码与方向以 `content/allaystorm/network/` 及注册入口为准。

| 目的 | 消息／规则 |
| --- | --- |
| 生命周期和稀疏状态 | `ClientboundStormStatePacket`、Center、Damage；Positions 双向各一类，服务端只接收当前有效来源。 |
| 大招计划 | `ClientboundStormWavePacket` 发布 Helix／Dome 开始、更新、锁定及中止；完整名单和已完成 rank 只由对应事件／恢复快照带入。Helix 参考历史有序且有界。 |
| 大招反馈 | `StormAttackGatheredPacket` 与双向 `StormAttackCompletedPacket` 以有界位图按名单 rank 表述就绪、有效与完成。分母必须是有效名单，不能用未知覆盖、未加载、排队或失败帧伪造退出。 |
| 星柱恢复 | `ClientboundStormColumnPacket`、`ClientboundStormColumnSnapshotRequest` 与双向 `StormColumnSnapshotPacket`。按需从已提交帧采集，绑定维度、柱、来源及请求令牌；最多每帧 4 柱，恢复不重播旧触地、伤害和动画事件。 |
| 圆环和地形反馈 | `ClientboundStormRingPacket` 与 `ServerboundStormRingReadyPacket`：服务端确认圆环身份和时窗；就绪门槛为 16 名中的 15 名。Blast 发送已执行的区段变更，原驻留页被替换前使用清除掩码。 |
| 外循环与晶洞 | 双向 `StormOuterPacket` 按稳定成员与外环代次同步放行／抵达。晶洞 Frame/Ready 使用单独版本，物理附着和实际接触不由远景视觉流推断。 |
| 战斗和互动 | Hit、WaveContact、`StormInteractionPackets` 提交身份化候选或有界按需样本。最终伤害、掉落和事件仍走服务端玩法路径。 |

Helix／Dome 的固定 START 预算 D 与已过 e 用 `10D×ready ≥ (10D−e)×eligible`。服务端重新判断名单资格和时窗，Dome 可确认集结退出，Helix 的完成须受 LOCK 约束。重复反馈幂等，错代或终止反馈不得释放新名单。LOCK 冻结实际选中成员与必要参考状态；重复快照不重新积累三帧就绪或重播交接。

近战拾取和交互只消费最新可用且同身份的命中快照；服务端按身份、成员、有限值和有界窗口处理请求，再经过原版攻击／受伤能否生效的规则，不另做全体位置、地形或轨迹模拟。

## GPU 发布、碰撞及导航

候选的成员、攻击状态、动作与发布代次一起提交，失败帧不能暴露新的状态或推进已提交就绪历史。GL 和原生后端拥有各自的运动／地形状态，显示只消费成功发布；共享模型动画、姿态和 HDR 光影路径不消费未提交候选。

风暴碰撞按 section 占用与页表管理，已知实心、已知空气和未知覆盖分开；爆炸掩码先于滞后的驻留页生效。地形采集留在世界所属线程，后台只处理数字快照。共享局部导航按稳定成员身份登记、搜索和消费路径；未知覆盖、容量不足及未完成任务不是局部无路。脱嵌修正作废失效就绪和路径，不能当作已确认触地／完成。具体缓冲尺寸、布局、纹理单元和加入时序由代码及 `particle-resources.json` 维护，不在本页复制常量表。
