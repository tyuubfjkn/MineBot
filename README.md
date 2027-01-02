# MineBot

MineBot 是 Minecraft Java 版的 **Fabric 生存伙伴模组**。伙伴会饿、会受伤，用自己的工具和背包采铁、交货、搭短桥。世界端负责执行动作，想用自然语言下达任务时再接入模型。

**[MineBot 0.6.0](https://github.com/tyuubfjkn/MineBot/releases/tag/v0.6.0-rc.1) 是预发布版，标签为 `v0.6.0-rc.1`。** 稳定版仍是 [0.2.0](https://github.com/tyuubfjkn/MineBot/releases/tag/v0.2.0)。从 0.5.0 升级前先退出游戏，备份同一时点的完整世界、配置和原模组。[更新记录](CHANGELOG.md) · [回退方法](docs/ops/rollback.md)

目标游戏版本包括 **26.4、26.4.1、26.3、26.2、26.1.2 和 1.21.11**。每版单独构建，同版单人、局域网房主和独立服共用一份 JAR。按[兼容表](docs/testing/fabric-versions.md)选匹配的 Fabric Loader、Fabric API 和 Carpet。单机无需另开服务器或安装服主管理工具。

预发布附件为 **6 个 Fabric JAR 和一份 `SHA256SUMS.txt`**。只选与游戏完整版本匹配的一个，例如 26.4 用 `minebot-0.6.0+mc26.4-fabric.jar`。按[核验步骤](docs/testing/fabric-versions.md#我该选哪个包)检查文件摘要，再把旧版移出所选实例的 `mods`。26.4 和 26.4.1 不能混用。

## 单人快速上手

按[安装与试玩指南](docs/testing/singleplayer.md#安装与撤回)装好模组。先开一个新的生存世界，关闭作弊也可以。找一块安全的平地，按 `T` 逐条输入，等伙伴出现后再叫它跟随。

```text
/minebot bot join MineBot
/minebot command follow MineBot
/minebot bot status MineBot
/minebot command stop MineBot
```

- **先选分组，再写操作和对象。** 按 Tab 看当前可用选项，`/minebot help command` 查固定动作。急停请用 **`/minebot stop all`** 或在 Esc → MineBot 里点「全部急停」。
- **已有伙伴**先用 `/minebot bot status` 看名单，再按当前名字 `join`。已登记却没出现时，先看[失败原因](docs/testing/singleplayer.md#遇到问题)，无需再创建。用 `/minebot bot rename MineBot Atlas` 改名后就用 Atlas 下令。伙伴离线时保留名字、背包和登记顺序。
- **想用两位伙伴**，单机原房主用 `/minebot admin limit Alex 2`，把 Alex 换成自己的游戏名。等名额保存后用 `/minebot bot create Nova` 登记并排队上线。以后用 `/minebot bot join Nova` 叫回。每位玩家默认可登记 1 位，含离线成员。管理员可设置 0–255。调低时最早登记的优先，超额者停工冻结。调高后手动重新上线，旧任务不会自动重启。

## 接着聊同一件事

用 `/minebot talk MineBot …` 追问或修改任务。默认上下文上限为 **65,536 个 token（64K）**，可用 `/minebot context limit MineBot 16384` 调小。用 `/minebot context status MineBot` 查估算用量，`/minebot context show MineBot` 查看最近的摘要和对话。所有 [`context` 指令](docs/commands.md#管理上下文)都在游戏端处理，不调用模型。后续请求带的历史越长，输入费用可能越高。

近期对话和较早的话题摘录只留在内存。明确用“记住……”说出的偏好通过过滤后可随世界保存，另存最近的任务摘要、已核实进度和容量设置。退出后再进世界，重新启用同一接口、叫回同一组伙伴即可接着问。记忆不会让伙伴自行开工。

用 `/minebot context clear MineBot` 清除当前世界本人这份名单在所有接口的记录和容量设置，匹配的 AI 任务也会停止。清空内存后，输入 `/minebot context status MineBot` 确认[磁盘已同步](docs/api-key.md#上下文存在哪里)。

## 切换模型、任务与模式

- **改模型。** 输入 `/minebot config model setup`。同一会话中保持地址和密钥不变，只改模型名，确认启用后旧任务取消，近期对话和剩余额度保留。换接口默认隔离对话，可[确认转交摘要](docs/api-key.md#换接口时怎样转交摘要)。退出世界后本机密钥清除。
- **换任务。** `/minebot talk MineBot 停一停` 在本地叫停，不消耗模型额度。要换任务可说“改成把铁送回来”。遇到含糊的改派，伙伴暂停等你说清楚。
- **切模式。** 主人可以在生存、创造、冒险和普通旁观模式下指挥。离开生存会停止跟随，切回来后请重新下令。非生存时 `return` 和 `retreat` 只走到下令时附近的安全位置。
- **改伙伴模式。** 有原版权限时可用 `/gamemode adventure MineBot`，也可以选 `survival` 或 `creative`。伙伴不能进入旁观模式。遇到重名按提示用 UUID 选择。冒险模式看工具和方块的使用权限，创造模式挖矿不产出矿物，搭桥仍扣取圆石。

`/minebot help` 可查完整用法。旧的 `/ai` 入口已经移除。详见[指令表](docs/commands.md)和[0.6.0 上下文验收范围](docs/testing/context-0.6.md)。

## 生存与分工

**你重生后不用重新召唤。** 死亡画面里活着的伙伴仍会受伤。同一连接重生且权限有效时，它保留身体、背包和生命。原本按固定指令跟随的伙伴近处走路，同维度相距至少 12 格才尝试安全传送。待命和急停保持，施工、交货和旧模型回复作废。

**伙伴自己死亡**后，普通生存会在核验存档后自动复活并待命。有效床或下界重生锚优先，成功用锚只扣一格。双方都死亡时先等主人。落点暂时受阻就等待，极限死亡无法复活。[查看受伤提醒、补给与复活规则](docs/survival-status.md)

头顶通常显示保存的名字、生命、饥饿和动作。你停在死亡画面时，附近原本能看到伙伴的访客仍能看到它的状态。真人普通受击不会群发提醒。26.1.2 与 1.21.11 中，伙伴加入真实计分板队伍时保留队伍规则，可能看到原版内部名，详见[显示限制](docs/appearance.md#改名和恢复名字)。

- **固定指令**无需密钥。输入 `/minebot command follow Atlas,Nova` 让两人跟随。单机施工先用 `/minebot config work preview` 核对区域，再用 `/minebot config work confirm` 授权 10 分钟。给伙伴合适的镐，对准可见矿脉，用 `/minebot command mine Atlas,Nova iron 3`，两人合计最多挖三块。手动搭桥另需确认预览。
- **AI 对话与任务**共用 `/minebot talk Atlas 把挖到的铁带给我` 这个入口。用 `/minebot config model setup` 打开本机遮罩输入框，[按接入指南配置](docs/api-key.md)。请勿把密钥写进聊天或指令。模型可能把提问理解成任务，单纯查状态请用 `status`。
- **模型调用可能计费**。连接测试、恢复 AI 任务也可能收费。共同任务共享决策。执行中默认每 10 秒发一次摘要，重要变化和任务续段可能提前触发。闲置时没有定时请求。世界端持续检查危险、权限和材料，危险时立即停手。AI 搭桥在已授权区域内通过现场检查后可以直接开工。

## 联机时谁能指挥

| 场景 | 权限和安装位置 |
| --- | --- |
| 单人、局域网 | 由原房主的游戏运行伙伴。开放局域网会停止旧任务并清除本次施工和模型授权。来访玩家即使有游戏管理权限也无法操纵房主的伙伴 |
| 装有 MineBot 的独立服 | 按[独立服安装说明](docs/ops/install.md)绑定主人或授予创建权。名额、伙伴指挥、施工和模型权限分别检查。服务器允许时可用原版客户端下令 |
| 未装 MineBot 的服务器 | 仅客户端装模组时可以照常游玩，无法创建或操作世界中的伙伴 |

[指令速查](docs/commands.md)列有分组示例和旧写法兼容范围。上一版记录见 [0.5.0 交互与模式验收](docs/testing/interaction-0.5.md)。

## 26.4 独立服历史验收记录

下表保留 P0–P6 当时的指令和本机隔离测试。当前操作以页首和[指令速查](docs/commands.md)为准。观察连接和模拟模型无法验证真人登录、双端画面或真实付费服务。各版成品的实测结果和待验项见[兼容表](docs/testing/fabric-versions.md)。

| 阶段 | 已验证的范围 | 记录 |
| --- | --- | --- |
| P0 角色 | 正版验证和白名单开启，两个无 OP 的观察连接各收到同一角色一次。实测主人下线、占位、存档冲突、保留物品开关及关服重启 | [构建](docs/testing/baseline.md) · [模组组合](docs/testing/dedicated.md) · [角色配置](docs/testing/sessions.md) · [重生](docs/testing/rejoin.md) |
| P1 指挥 | 已验证点名、权限、中英文昵称、重启后恢复、私密查询、急停、危险预警、有限让路、头顶状态发包和物资求助 | [第一次上线](docs/testing/first-join.md) · [急停](docs/testing/stopping.md) · [三大定律](docs/testing/laws.md) · [头顶状态](docs/testing/overhead.md) · [补给](docs/testing/supplies.md) |
| P1 行走 | 跟随、等待、返回、撤离、行走中改名和急停。已在主世界实测门洞、打开的木门、整格台阶、断崖和临时封路 | [路线与实测](docs/testing/navigation.md) |
| P2 施工权限 | 允许区、禁区、准星选矿、原位换矿和区块重载。默认关闭方块改动 | [划定施工区](docs/testing/work-zone.md) |
| P2 采铁 | 指向原矿后用 `/minebot command mine MineBot iron 3` 采铁。已验证生存挖掘、镐的消耗、补给、急停、物品容量和危险拦截 | [采矿说明与实测](docs/testing/mining.md) |
| P2 交货 | 用 `/minebot command deliver MineBot` 交出最近一次采矿捡到的物品。已验证赠物分离、部分拾取、混堆、断线和重复交货 | [交货说明与实测](docs/testing/delivery.md) |
| P2 搭桥 | 准星指向岸边最后一块实心方块，用 `/minebot command bridge MineBot 3` 看预览，30 秒内输入 `/minebot command confirm MineBot`。已验证补料、权限、急停和施工进度 | [搭桥站位与实测](docs/testing/bridge.md) |
| P2 全程试玩 | 关闭模型，用固定口令从下矿走到交货，再搭桥。另用测试入口核实采矿、返回、交付三步能依次完成，中断会报告实收数量 | [从上线到交货](docs/testing/offline-trip.md) |
| P3 英文请求 | 本地核对模型回复中的角色、顺序、指向和数量。已测试英文表达、否定句、歧义和错误回复 | [怎样核对英文请求](docs/testing/intent.md) |
| P3 密钥设置 | 独立 Linux 工具支持隐藏输入、可选连接测试和轮换。已在临时环境验证文件权限及失败时保留旧配置 | [怎样添加 API Key](docs/api-key.md) · [向导实测](docs/testing/setup.md) |
| P3 模型接口 | 服务端异步请求、权限、并发、用量和六种服主状态。已验证两次调用共用连接、慢回复、取消和重启后的计数 | [模型适配与实测](docs/testing/model-provider.md) |
| P3 等待与改口 | 等待时能查进度或急停。已验证 20 秒慢回复、玩家先挖走目标、半途断网、重启后限额和拒绝无效采矿后继续安全跟随。改派工作时，即使新任务未通过现场检查，原采矿、搭桥或交货也可能停止，需要重新下令 | [等待时怎么做](docs/testing/pending.md) |
| P3 一句话采铁 | 用一条英文请求采铁、返回并交货。测试覆盖主人移动、刷怪、临时故障、主动取消和另一名玩家先采走目标 | [试玩方法与实测用时](docs/testing/english.md) |
| P4 伙伴外观 | 可为每位伙伴选不同皮肤，下次正常上线生效。已验证出站玩家资料、装备、缓存恢复与超时降级。双端画面待验收 | [皮肤目录和指令](docs/appearance.md) · [选择与存档](docs/testing/skin-selection.md) · [上线验证](docs/testing/appearance.md) |
| P5 多伙伴分工 | 两名伙伴共用一次英文解析，可单独叫停。固定口令能分配采矿总量、预览一座桥、指定施工者，也能让伙伴轮流通过窄路 | [双伙伴试玩](docs/testing/team.md) · [分矿、搭桥和让路](docs/testing/reservations.md) |
| P6 行为与性能 | 核对离线玩法、模拟接口和双伙伴施工，分开统计等待、动手、取消、超时和实际交货 | [三场试玩与复测](docs/testing/acceptance.md) · [五组性能对照](docs/testing/performance.md) |

名牌遮挡、皮肤和装备仍需两名玩家按[双客户端验收单](docs/testing/vanilla-clients.md)分别观察。

## 阅读顺序

| 想了解什么 | 从这里开始 |
| --- | --- |
| 自己玩单人生存 | [指令与回退](docs/testing/singleplayer.md) · [0.6.0 验收](docs/testing/context-0.6.md) · [各版成品与限制](docs/testing/fabric-versions.md) |
| 准备测试服或撤回安装 | [安装步骤](docs/ops/install.md) · [依赖和校验值](THIRD_PARTY_NOTICES.md) · [停用和回退](docs/ops/rollback.md) |
| 第一次带伙伴下矿 | [入门讲解](docs/MineBot-入门讲解.md) · [英文指令](docs/commands.md) |
| 伙伴何时停手、提醒或求助 | [生存状态和三大定律](docs/survival-status.md) |
| 名字、外观和模型接入 | [外观](docs/appearance.md) · [API Key](docs/api-key.md) |
| 开发与验证 | [0.4.0 生存设计](docs/superpowers/specs/2027-01-01-minebot-survival-design.md) · [实施计划](docs/superpowers/plans/2027-01-01-minebot-survival.md) · [0.3.0 技术设计](docs/superpowers/specs/2026-12-28-minebot-agent-design.md) · [A0–A6 开发计划](docs/superpowers/plans/2026-12-28-minebot-a0-a6.md) · [多版本设计方案](docs/superpowers/specs/2026-12-27-fabric-client-multiversion-design.md) · [分阶段计划](docs/superpowers/plans/2026-12-25-minebot.md) · [开源项目调研](docs/2026-12-25-minebot-github-research.md) |

## 参与开发

用 JDK 25 构建。省略 `-Ptarget` 时默认选择 [Minecraft 26.4](gradle/targets/26.4.properties)。其他目标的运行时 Java、Loader、Fabric API 和 Carpet 版本见[各版依赖锁](gradle/targets/)。保持在线身份验证和白名单，不给角色授予 OP。测试使用全新世界、模拟模型和假凭据。

主枝 `MainBranch` 保存源码、自动化测试、构建文件、示例配置和文档。每次提交聚焦一项可验证的改动。外部贡献者可从主枝建立短期分支，通过拉取请求提交变更。[参与开发](CONTRIBUTING.md)中列出了复现步骤、测试命令和隐私注意事项。

构建与实测范围见[发布检查表](docs/ops/release-checklist.md)。仅将已验证的发行包作为 GitHub Release 附件发布。世界、日志、私人配置、密钥和外部模组 JAR 均留在本地。涉及越权、隐私或物品复制的情况请先看[安全问题反馈](SECURITY.md)。

## 许可

本项目代码采用 [MIT 许可](LICENSE)。Minecraft、Fabric、Carpet 和构建工具各自遵循其原有条款。MineBot 为独立社区项目，与 Mojang 或 Microsoft 无隶属关系。
