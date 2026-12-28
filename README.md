# MineBot

MineBot 是 Minecraft Java 版的 **Fabric 生存伙伴模组**。伙伴有自己的生命、饥饿值和背包，能跟随、采铁、交货和搭短桥。

> **[下载最新版 MineBot（Fabric）](https://github.com/tyuubfjkn/MineBot/releases/latest)** · [所有发布版本](https://github.com/tyuubfjkn/MineBot/releases)
>
> 打开下载页，按启动器显示的 Minecraft 完整版本选一行，下载 MineBot、Fabric API 和 Carpet。已有匹配的依赖可以跳过。玩游戏无需下载 `Source code` 或服主管理工具。

MineBot 0.2.0 支持 **26.4.1、26.4、26.3、26.2、26.1.2 和 1.21.11**。每个游戏版本单独打包，同版的单人、局域网房主和独立服共用一份 JAR。文件名、校验值和测试范围见[兼容表](docs/testing/fabric-versions.md)。

## 单人快速上手

按[安装与试玩指南](docs/testing/singleplayer.md#安装与撤回)把 MineBot、Fabric API 和 Carpet 装到自己的 Fabric 实例。单人世界由你的游戏直接运行，无需另开服务器或安装服主管理工具。

新建生存世界，关闭作弊，在主世界找一处空地。按 `Esc` 找到 **MineBot**，点「召唤」。也可以直接按 `T`，逐条发送下面的指令。等伙伴出现再让它跟随，走几步后查状态、急停，最后让它离开。全程无需密钥或角色配置，没有模型费用。

```text
/ai MineBot {join}
/ai MineBot {follow}
/ai MineBot {status}
/ai MineBot {stop}
/ai MineBot {leave}
```

在面板点「添加 Nova」，等登记成功后用 `/ai Nova {join}` 叫来第二名伙伴。改名后用新名字发令。重进世界需要重新召唤。**紧急时用 `/ai all {stop}` 叫停自己的所有伙伴。**

施工和模型默认关闭。想采铁或搭桥，先在「工作区域」预览并确认固定范围，10 分钟内有效。所有[固定口令](docs/commands.md)都能在关闭模型时使用。

## 联机时谁能指挥

- **单人转局域网**　通过核验的伙伴留在原地待命，保留背包。旧任务、施工授权和本次模型设置失效。只有本机原房主能重新下令。访客即使能使用游戏管理命令，也不能指挥伙伴。打开菜单时世界仍在运行。
- **独立服**　先[在本机空白测试服安装模组](docs/ops/install.md)，按[首次上线说明](docs/testing/first-join.md)登记角色和主人。示例角色可用 `/ai MB-Scout {rename MineBot}` 改名。施工区和模型由服主配置。
- **加入者**　客户端与运行世界的一端须使用相同的 Minecraft 版本。若服务器允许，可用原版客户端加入。选装 MineBot 时也要装匹配的 Fabric Loader、Fabric API 和 Carpet。独立服支持面板且你有绑定角色时，可在面板指挥自己的伙伴。只在自己客户端安装，无法在未装 MineBot 的服务器创建伙伴。

## 生存与分工

伙伴会在低血量、缺食物、工具快坏或背包已满时私聊主人。附近玩家可以看头顶状态。要挖的矿石底面挂着朝下的滴水石锥时，伙伴会停手，并提醒视线内、相距不超过 8 格且受威胁的旁人。[连续几块矿都有危险](docs/testing/acceptance.md#同一条指令里有两处危险)时，伙伴会逐处检查，避免漏掉后面的玩家。等待补给时，如果复查发现矿石或桥位已不安全，主人会收到一次停工原因和进度。工具与背包详情仅给主人。用 `/ai MineBot {return}` 叫它走回来，`/ai MineBot {retreat}` 让它放弃当前任务并跟着你撤离。

普通聊天不会给伙伴派任务。想用英文一句话分工，单机或局域网房主可在[模型设置](docs/testing/singleplayer.md#可选模型与费用)启用本次连接，独立服由服主[配置模型和用量](docs/api-key.md)。**试连、任务请求和自动补试都可能收费。** 等 MineBot 和 Nova 分别上线，给 MineBot 一把能挖铁的镐，对准允许开采的铁矿输入下面这句。

```text
/ai MineBot,Nova {MineBot, mine the iron block I'm pointing at. Nova, follow me.}
```

正常情况下，两位伙伴共用一次模型请求。MineBot 负责挖一块铁矿，Nova 跟着你。刷怪、移动和遇阻由服务器在本地检查。查询和急停不用等模型。输入 `/ai MineBot {stop}` 只喊停采矿者，`/ai all {stop}` 叫停你能控制的所有伙伴。模型不能代你确认搭桥或直接改方块。

## 26.4 独立服历史验收记录

下表汇总 P0–P6 各阶段的本机隔离测试。观察连接和模拟模型无法验证真人登录、双端画面或真实付费服务。各版成品的实测结果和待验项见[兼容表](docs/testing/fabric-versions.md)。

| 阶段 | 已验证的范围 | 记录 |
| --- | --- | --- |
| P0 角色 | 正版验证和白名单开启，两个无 OP 的观察连接各收到同一角色一次。实测主人下线、占位、存档冲突、保留物品开关及关服重启 | [构建](docs/testing/baseline.md) · [模组组合](docs/testing/dedicated.md) · [角色配置](docs/testing/sessions.md) · [重生](docs/testing/rejoin.md) |
| P1 指挥 | 已验证点名、权限、中英文昵称、重启后恢复、私密查询、急停、危险预警、有限让路、头顶状态发包和物资求助 | [第一次上线](docs/testing/first-join.md) · [急停](docs/testing/stopping.md) · [三大定律](docs/testing/laws.md) · [头顶状态](docs/testing/overhead.md) · [补给](docs/testing/supplies.md) |
| P1 行走 | 跟随、等待、返回、撤离、行走中改名和急停。已在主世界实测门洞、打开的木门、整格台阶、断崖和临时封路 | [路线与实测](docs/testing/navigation.md) |
| P2 施工权限 | 允许区、禁区、准星选矿、原位换矿和区块重载。默认关闭方块改动 | [划定施工区](docs/testing/work-zone.md) |
| P2 采铁 | 指向原矿后用 `/ai MineBot {mine iron 3}` 采铁。已验证生存挖掘、镐的消耗、补给、急停、物品容量和危险拦截 | [采矿说明与实测](docs/testing/mining.md) |
| P2 交货 | 用 `/ai MineBot {deliver}` 交出最近一次采矿捡到的物品。已验证赠物分离、部分拾取、混堆、断线和重复交货 | [交货说明与实测](docs/testing/delivery.md) |
| P2 搭桥 | 准星指向岸边最后一块实心方块，用 `/ai MineBot {bridge 3}` 看预览，30 秒内输入 `/ai MineBot {confirm}`。已验证补料、权限、急停和施工进度 | [搭桥站位与实测](docs/testing/bridge.md) |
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
| 自己玩单人生存 | [面板、指令与回退](docs/testing/singleplayer.md) · [26.4 验收记录](docs/testing/client-26.4.md) · [各版成品与限制](docs/testing/fabric-versions.md) |
| 准备测试服或撤回安装 | [安装步骤](docs/ops/install.md) · [依赖和校验值](THIRD_PARTY_NOTICES.md) · [停用和回退](docs/ops/rollback.md) |
| 第一次带伙伴下矿 | [入门讲解](docs/MineBot-入门讲解.md) · [英文指令](docs/commands.md) |
| 伙伴何时停手、提醒或求助 | [生存状态和三大定律](docs/survival-status.md) |
| 名字、外观和模型接入 | [外观](docs/appearance.md) · [API Key](docs/api-key.md) |
| 开发与验证 | [技术设计](docs/minebot-v0.3.md) · [多版本设计方案](docs/superpowers/specs/2026-12-27-fabric-client-multiversion-design.md) · [分阶段计划](docs/superpowers/plans/2026-12-25-minebot.md) · [开源项目调研](docs/2026-12-25-minebot-github-research.md) |

## 参与开发

用 JDK 25 构建。省略 `-Ptarget` 时默认选择 [Minecraft 26.4](gradle/targets/26.4.properties)。其他目标的运行时 Java、Loader、Fabric API 和 Carpet 版本见[各版依赖锁](gradle/targets/)。保持在线身份验证和白名单，不给角色授予 OP。测试使用全新世界、模拟模型和假凭据。

主枝 `MainBranch` 保存源码、自动化测试、构建文件、示例配置和文档。每次提交聚焦一项可验证的改动。外部贡献者可从主枝建立短期分支，通过拉取请求提交变更。[参与开发](CONTRIBUTING.md)中列出了复现步骤、测试命令和隐私注意事项。

构建与实测范围见[发布检查表](docs/ops/release-checklist.md)。仅将已验证的发行包作为 GitHub Release 附件发布。世界、日志、私人配置、密钥和外部模组 JAR 均留在本地。涉及越权、隐私或物品复制的情况请先看[安全问题反馈](SECURITY.md)。

## 许可

本项目代码采用 [MIT 许可](LICENSE)。Minecraft、Fabric、Carpet 和构建工具各自遵循其原有条款。MineBot 为独立社区项目，与 Mojang 或 Microsoft 无隶属关系。
