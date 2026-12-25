# MineBot 生存伙伴 · GitHub 调研与功能拆解

> 当前方向见 [v0.3 指令模式](minebot-v0.3.md)。下文保留 v0.2 调研记录。自主行为、Python 调度和长期记忆已移出首版。

2026-12-25 ｜ 早期生存伙伴方案 v0.2 ｜ 仅做源码与文档调研

**建议先在独立的 26.4 测试服验证一名伙伴。** 游戏端先试 Fabric API 和 Carpet 两个依赖。任务设计重点看 mc_aiplayer，寻路对照 SecondBrainEngine 与 mineflayer-pathfinder，语言理解后接 Python。首个成功场景是玩家让伙伴跟上、绕墙、停步，再断线重登，整个过程没有误挖、误伤、瞬移或回血。这个场景不需要付费模型。

兼容性目标为 Fabric 26.4、Loader 0.20.1、Java 25、正版验证和白名单。未登录正式服，未编译或启动这些库。下表的「候选」表示版本声明符合或与游戏版本无关。分支链接今后可能更新，具体版本要在通过实测后锁定。

## 1. 值得先读的 GitHub 仓库

### 游戏端候选与可选组件

| 项目与许可 | 已核对的入口 | 用法及限制 |
| --- | --- | --- |
| [Fabric API](https://github.com/FabricMC/fabric-api/releases/tag/0.169.4%2B26.4) · [Apache-2.0](https://github.com/FabricMC/fabric-api/blob/0.169.4%2B26.4/LICENSE) | [0.169.4+26.4 的依赖声明](https://github.com/FabricMC/fabric-api/blob/0.169.4%2B26.4/src/main/resources/fabric.mod.json)、[命令注册](https://github.com/FabricMC/fabric-api/blob/0.169.4%2B26.4/fabric-command-api-v2/src/main/java/net/fabricmc/fabric/api/command/v2/CommandRegistrationCallback.java)、[服务器每刻事件](https://github.com/FabricMC/fabric-api/blob/0.169.4%2B26.4/fabric-lifecycle-events-v1/src/main/java/net/fabricmc/fabric/api/event/lifecycle/v1/ServerTickEvents.java) | **优先测试**。声明 Loader ≥0.20.0、Java ≥25。注册 `/ai`，在服务器每刻检查取消、避险和执行结果。先查同版本是否已装，避免重复加载。 |
| [Fabric Carpet](https://github.com/gnembon/fabric-carpet/releases/tag/v26.4.1) · [MIT](https://github.com/gnembon/fabric-carpet/blob/v26.4.1/LICENSE) | [假人创建](https://github.com/gnembon/fabric-carpet/blob/v26.4.1/src/main/java/carpet/patches/EntityPlayerMPFake.java)、[动作接口](https://github.com/gnembon/fabric-carpet/blob/v26.4.1/src/main/java/carpet/fakes/ServerPlayerInterface.java)、[动作实现](https://github.com/gnembon/fabric-carpet/blob/v26.4.1/src/main/java/carpet/helpers/EntityPlayerActionPack.java) | **优先测试**。26.4.1 明确列出 MC 26.4。利用假人和输入动作，生命周期、寻路和权限由我们补齐。把内部方法封装在一个适配器里，升级时优先回归。 |
| [Styled Nicknames](https://github.com/Patbox/StyledNicknames/blob/1.15.0%2B26.4/README.md) · [LGPL-3.0](https://github.com/Patbox/StyledNicknames/blob/1.15.0%2B26.4/LICENSE) | [1.15.0+26.4 配置](https://github.com/Patbox/StyledNicknames/blob/1.15.0%2B26.4/README.md#L21-L32) | **可选**。角色显示名和玩家列表分别配置，列表开关默认关闭。首版自己做私聊署名与称呼。需要同步 Tab 时再测试，头顶名牌单独验收。 |
| [Pathetic](https://github.com/bsommerfeld/pathetic/blob/trunk/README.md) · [MIT](https://github.com/bsommerfeld/pathetic/blob/trunk/LICENSE) | [Java 寻路接口](https://github.com/bsommerfeld/pathetic/blob/trunk/api/src/main/java/de/bsommerfeld/pathetic/api/pathing/Pathfinder.java) | **对照候选**。输入起终点和环境上下文，仍需提供哪些格可走、碰撞与角色动作。先用有搜索上限的局部 A*，同地图对比后再决定是否引入。 |
| [Pydantic](https://github.com/pydantic/pydantic/blob/main/README.md) · [MIT](https://github.com/pydantic/pydantic/blob/main/LICENSE) | [严格校验](https://github.com/pydantic/pydantic/blob/main/docs/concepts/strict_mode.md) | **接模型时用**。Python 验证动作类型、数量、缺失和多余字段。游戏端复核角色权限和世界状态。不会因为模型返回合法 JSON 就准许施工。 |

### 最接近的现成 AI 与行动项目

| 参考项目 | 值得读的代码 | 取舍 |
| --- | --- | --- |
| [mc_aiplayer](https://github.com/zoyluoblue/mc_aiplayer/blob/main/README.md) · [MIT](https://github.com/zoyluoblue/mc_aiplayer/blob/main/LICENSE) | [任务接口](https://github.com/zoyluoblue/mc_aiplayer/blob/main/src/main/java/io/github/zoyluo/aibot/task/Task.java)、[严格生存策略](https://github.com/zoyluoblue/mc_aiplayer/blob/main/docs/OPERATING_PROFILES.md#L66-L85)、[分离测试服和正式服命令](https://github.com/zoyluoblue/mc_aiplayer/blob/main/docs/TESTING_AND_EVIDENCE.md) | **最接近玩法**。借鉴任务中止、进度、可见性、禁止强制拾取与传送。目标为 1.21.3。只恢复记忆，重启不能自动恢复挖放。 |
| [SecondBrainEngine](https://github.com/sailex428/SecondBrainEngine/blob/main/README.md) · [LGPL-3.0](https://github.com/sailex428/SecondBrainEngine/blob/main/LICENSE) | [NPCSpawner → 寻路 → AltoClef 任务](https://github.com/sailex428/SecondBrainEngine/blob/main/src/testmod/java/me/sailex/otomaton/Otomaton.java#L36-L48)、[构建版本](https://github.com/sailex428/SecondBrainEngine/blob/main/settings.gradle.kts#L18-L22) | **最接近服务端控制方式**。借鉴每个角色独立控制器。所查构建列表最高 1.21.11，示例每次随机 UUID 也不适合长期伙伴。其[旧版 Automatone](https://github.com/sailex428/Automatone/blob/main/README.md)已停止维护。 |
| [Quackingly](https://github.com/StXaviersOfficial/Quackingly/blob/main/README.md) · [MIT](https://github.com/StXaviersOfficial/Quackingly/blob/main/LICENSE) | [CompanionManager](https://github.com/StXaviersOfficial/Quackingly/blob/main/src/main/java/com/quackcraft/quackingly/companion/CompanionManager.java#L60-L95) | 1.21.1 单人伙伴。参考按玩家维护会话、异步上线、失败反馈。多人服还要复核绑定、处理玩家在上线过程中离开。 |
| [AI-Player](https://github.com/shasankp000/AI-Player/blob/26.3/README.md) · 许可标注冲突 | [26.3 构建参数](https://github.com/shasankp000/AI-Player/blob/26.3/gradle.properties)、[模组信息](https://github.com/shasankp000/AI-Player/blob/26.3/src/main/resources/fabric.mod.json)、[根许可](https://github.com/shasankp000/AI-Player/blob/26.3/LICENSE) | 同样用 Carpet，跟随被作者标记为实验性。模组信息写 MIT，根文件为 GPL v2 文本。只读设计，不复制源码。 |
| [Mindcraft](https://github.com/mindcraft-bots/mindcraft/blob/develop/README.md) · [MIT](https://github.com/mindcraft-bots/mindcraft/blob/develop/LICENSE) | [自保与任务打断](https://github.com/mindcraft-bots/mindcraft/blob/develop/src/agent/modes.js#L24-L45)、[跟随](https://github.com/mindcraft-bots/mindcraft/blob/develop/src/agent/library/skills.js#L5096)、[交付物品](https://github.com/mindcraft-bots/mindcraft/blob/develop/src/agent/library/skills.js#L3570) | JavaScript + Mineflayer。参考高频本地反应和低频决策分开。禁用运行模型生成代码的方案，不引入自动作弊、垫脚或擅自拆路。 |
| [Baritone](https://github.com/cabaletta/baritone/releases) · [LGPL-3.0](https://github.com/cabaletta/baritone/blob/1.21.4/LICENSE) | [玩家上下文](https://github.com/cabaletta/baritone/blob/1.21.4/src/api/java/baritone/api/utils/IPlayerContext.java#L20-L47) | 查到的 v1.20.0 发布针对 MC 26.3，所查接口依赖客户端类。即使有对应 MC 版本，也要验证服务端适用性。 |
| [Mineflayer](https://github.com/PrismarineJS/mineflayer/blob/master/lib/version.js) · [MIT](https://github.com/PrismarineJS/mineflayer/blob/master/LICENSE) | [已测版本](https://github.com/PrismarineJS/mineflayer/blob/master/lib/version.js)、[26.4 适配 PR](https://github.com/PrismarineJS/mineflayer/pull/4263)、[放置结果判断](https://github.com/PrismarineJS/mineflayer/blob/master/lib/plugins/place_block.js) | 外部正版账号路线备选。所查主分支已测列表止于 26.1。PR 尚未合并，作者测的是离线认证 Paper。不能用它推断已在正版 Fabric 26.4 通过。 |
| [mineflayer-pathfinder](https://github.com/PrismarineJS/mineflayer-pathfinder/blob/master/lib/goals.js) · [MIT](https://github.com/PrismarineJS/mineflayer-pathfinder/blob/master/LICENSE) | [跟随和放置目标](https://github.com/PrismarineJS/mineflayer-pathfinder/blob/master/lib/goals.js#L332-L413)、[移动默认值](https://github.com/PrismarineJS/mineflayer-pathfinder/blob/master/lib/movements.js#L20-L112) | 借鉴移动目标重算、视线和站位。默认可挖掘、搭柱和跑酷，有可垫脚材料。跟随时直接排除所有需改动方块的边，并在动作层拒绝挖放。 |
| [mineflayer-collectblock](https://github.com/PrismarineJS/mineflayer-collectblock/blob/master/src/CollectBlock.ts) · [MIT](https://github.com/PrismarineJS/mineflayer-collectblock/blob/master/LICENSE) | [矿脉搜索](https://github.com/PrismarineJS/mineflayer-collectblock/blob/master/src/BlockVeins.ts)、[采集与取消](https://github.com/PrismarineJS/mineflayer-collectblock/blob/master/src/CollectBlock.ts) | 借鉴挖掘、等待掉落、拾取、取消的分段。原搜索按立方体找同类，可能跨对角。本项目用六面相邻、两种铁矿、发令时可见的固定集合。满包停手，不自动存箱。 |

许可为所查仓库文件标记。引用方案不要求安装表中所有组件。实际引入、再分发或复制代码前，应按选定提交检查对应文件与第三方依赖的许可。

## 2. 源码里会改变做法的四个细节

1. **重登会改变生存状态。** Carpet 的 [createFake](https://github.com/gnembon/fabric-carpet/blob/v26.4.1/src/main/java/carpet/patches/EntityPlayerMPFake.java#L60-L119) 解析身份后异步加入，加载数据后又用传入位置定位，并调用 `setHealth(20.0F)`。[死亡分支](https://github.com/gnembon/fabric-carpet/blob/v26.4.1/src/main/java/carpet/patches/EntityPlayerMPFake.java#L265-L272)另有恢复生命、重置食物和退出逻辑。首次加入、正常重登、死亡后加入必须分开测试。普通重登要沿用旧位置和旧生命，死亡只按世界规则重生。若默认流程无法满足，先评估独立适配，不能靠允许重复召唤来掩盖。
2. **名字会影响假人身份。** [生成流程](https://github.com/gnembon/fabric-carpet/blob/v26.4.1/src/main/java/carpet/patches/EntityPlayerMPFake.java#L62-L81)可能按名字解析已有 UUID。要先验证保留的角色身份，再创建，不能拿昵称反复生成。设置中 [commandPlayer 默认仅限管理员](https://github.com/gnembon/fabric-carpet/blob/v26.4.1/src/main/java/carpet/CarpetSettings.java#L595-L604)，[命令内部](https://github.com/gnembon/fabric-carpet/blob/v26.4.1/src/main/java/carpet/commands/PlayerCommand.java#L164-L181)对假人和真人的限制不同。保留管理员限制，普通玩家只走绑定 UUID 的 `/ai` 入口。若解析可能指向真人，直接拒绝。
3. **攻击键也可能打到人。** [ATTACK 分支](https://github.com/gnembon/fabric-carpet/blob/v26.4.1/src/main/java/carpet/helpers/EntityPlayerActionPack.java#L430-L457)按当前瞄准结果区分实体和方块，某些动作会攻击实体。只在命中目标方块且无遮挡时允许挖掘，每刻在真正执行前复查。用旁观者突然经过准星验证。若动作队列无法保证这一点，就用只接收方块目标的正常生存破坏流程。
4. **急停需要同时取消计划和动作。** [stopAll](https://github.com/gnembon/fabric-carpet/blob/v26.4.1/src/main/java/carpet/helpers/EntityPlayerActionPack.java#L188-L205)能清空 Carpet 动作和移动，但协调服务可能稍后才回复。服务端先让旧任务编号失效，再撤销预览、路径、使用和挖掘。另测搭桥边缘松开潜行时的坠落风险。没有安全站位时拒绝开始。

## 3. 首版具体功能与验收

| 编号 | 自己要实现的行为 | 怎么判断做对了 |
| --- | --- | --- |
| P0.1 身份与上线 | 绑定主人 UUID、固定伙伴 ID、角色 UUID。区分首次、重登、死亡。上线请求未完成时防止重复创建，主人离线取消请求 | 连续两次上线只出现一个伙伴。另一玩家不能控制，撞名不会加载真人档案。残血退出、重启、死亡各测一次，核对位置、生命、饥饿、物品和耐久 |
| P0.2 名称与状态 | 默认沿用角色游戏名。支持改名、恢复原名、可编辑昵称、状态查询。保留原身份，改名不重启角色 | 改名时跟随继续，旧称呼失效，重登仍记得新名。无论昵称是什么都能直接说 `/ai all {stop}` |
| P0.3 动作与中断 | 转向、移动、跳、切换物品、进食、举盾、停止。在围好的区域单测破坏和放置各一格 | 等待模型、行走、挖掘、搭桥时分别急停，最迟下一游戏刻停止发动作。模拟断线和迟到结果，旧任务不复活 |
| P1.1 跟随与等待 | 优先选择玩家侧后方 2–4 格，避开准星和门口。只搜已加载区域，用地形快照计算，行动前复查。等待允许自保，急停冻结主动动作，撤离改为跟随 | 100 格路线走 5 次，至少 4 次进终点 4 格内。死路 5 秒内报告，零挖放、不瞬移。跨维度或远距离传送时取消 |
| P1.2 感知与自保 | 可见敌怪、落差、岩浆预警。按危险位置去重。受威胁时后退或举盾，必要时吃自备食物。仅按要求提醒看得见的矿 | 远离危险、不追怪、不误伤玩家。能说出为什么停下。险情解除后可恢复跟随，施工仍要重新授权 |
| P1.3 英文指令与记忆 | 固定指令本地处理。复杂话语异步解析。模型只选动作、目标引用和数量，不能填写任意坐标或控制台命令。SQLite 记地点、观察时间、结束原因和任务摘要 | 跟随、撤离、采矿、搭桥各测三种说法。含糊就问。模型断网仍可跟随、撤离、急停。不能凭记忆重新开工 |
| P2.1 限量采铁 | 发令时冻结准星和可见六邻接矿格，最多 8 块。伙伴再检查可达性、工具、空间、落沙、流体与施工范围 | 指定 3 块时不挖第 4 块、对角矿、新露出的矿或挡路石头。有人挡住、越界或背包满就停 |
| P2.2 收益与交还 | 分开记录破坏数、可归属掉落、已拾取、已交付。限定同一在线会话内最近一次采矿。混堆不明确时请玩家指定数量 | 破坏 3 块不等于交 3 个物品。撤退后仍能交付，重复请求不重复丢物。死亡、掉线、重启后旧收益指代失效 |
| P2.3 短桥 | 固定起点、水平朝向和 1–5 格直线，预览材料消耗。绑定玩家 30 秒内确认。每格复核空气、支撑面、站位、视线和实际消耗 | 缺料或预览后出现障碍，开工前零消耗。正常 3 格消耗 3 块圆石。中断保留已放部分，绝不强行覆盖 |

**统一约束**　发令后移动超过 4 格、目标变化或解析超过 10 秒，未开始的挖放请求作废。单独计时的桥梁确认只绑定最新预览。变更世界只允许在划定的测试区内，正式服默认关闭。角色动作以服务端当刻状态为准，游戏主线程不等模型。

## 4. 推荐分工和验证顺序

**Java 侧**拥有身份、昵称、授权、现场快照、路径和动作队列。建议把绑定及昵称持久化到服务端的伙伴档案，避免服主电脑离线时失去控制权信息。**Python 侧**只解释复杂自然语言并维护 SQLite 记忆，通过世界 ID 和伙伴 ID 引用角色。两边不能同时改同一份身份数据。这是对 v0.2 存储分工的细化建议。

例如玩家说 `/ai MineBot {Mine three blocks from this iron vein.}`，服务端先保存现场编号和准星，模型只需返回「采铁、这次指向的目标、最多三块」。即使它回答时玩家已转头，也只能从先前保存的集合取目标。玩家若已喊停，整个回答作废。

1. **先做 P0 的隔离验证。** 匹配目标版本与现有性能、自助传送模组，空白测试世界，两个普通测试玩家。先检查无 AI 的服，再加入 Fabric API、Carpet 和最小控制逻辑。记录每次身份、位置与物品变化。重登回血、重复掉落或控制越权任何一项未解决，都不开放采集。
2. **再做 P1，先固定口令，再测自由表达。** 记录跟随成功率、卡住原因和急停延迟。相同场景无伙伴与单伙伴各运行 10 分钟，比较每刻耗时 P95，建议总值低于 50 毫秒且增量不超过 5 毫秒。只有局部寻路不达标再对照 Pathetic。
3. **最后做 P2。** 先一块矿再多块，先平地缺口再短桥。按正常、打断、他人插入、掉线四类测试记录每个动作的实际结果。通过短桥和交付才称为第一版可玩。
4. **第二个伙伴出现后再加共享调度。** 先共享明确允许的地点与任务进度，分开保存背包、动作、权限和停止状态。对同一矿格或物资做独占预留。复杂目标可以让子代理分工规划与复核，任何子代理都不能代替玩家授权。首版无需单独部署多代理框架。

**备选路线的触发条件**　如果 Carpet 无法安全保持身份或正常生存状态，再单独评估专用正版账号客户端。先在同版、同验证方式下跑通登录、移动、背包、挖放、重连六项才切换，不以关闭正版验证或改正式服版本解决兼容性。
