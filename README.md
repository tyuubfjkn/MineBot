# MineBot

MineBot 是面向 Minecraft Java 版的 Fabric 服务端模组。玩家用英文指令指挥自己的生存伙伴。设计目标是让伙伴使用自己的背包和工具，在游戏规则允许的范围内跟随、采铁、交货和搭桥。

**开发版，仅用于独立空世界。** 先按照[第一次让伙伴上线](docs/testing/first-join.md)准备营地和角色。使用示例注册名，依次改名、上线、跟随和急停。每条指令单独发送。等到伙伴上线再发 `follow`，走一段路再发 `stop`。

```text
/ai MB-Scout {rename MineBot}
/ai MineBot {join}
/ai MineBot {follow}
/ai MineBot {status}
/ai MineBot {stop}
/ai MineBot {leave}
```

伙伴会在低血量、缺食物、工具快坏或背包已满时私聊主人。附近玩家能收到头顶状态，工具与背包详情只发给主人。用 `/ai MineBot {return}` 叫它走回来，`/ai MineBot {retreat}` 让它放弃当前任务并跟着你撤离。

普通聊天不会给伙伴派任务。固定口令在本地处理。自然语言功能默认关闭，启用后也只能提出有限的动作计划。目标、权限、施工范围和玩家安全由服务端逐步检查。

## 验收进度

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
| P3 等待与改口 | 等待时能查进度或急停。已验证 20 秒慢回复、玩家先挖走目标、半途断网、重启后限额和无效指令不顶掉原任务 | [等待时怎么做](docs/testing/pending.md) |
| P3 一句话采铁 | 用一条英文请求采铁、返回并交货。测试覆盖主人移动、刷怪、临时故障、主动取消和另一名玩家先采走目标 | [试玩方法与实测用时](docs/testing/english.md) |
| P4 伙伴外观 | 可为每位伙伴选不同皮肤，下次正常上线生效。已验证出站玩家资料、装备、缓存恢复与超时降级。双端画面待验收 | [皮肤目录和指令](docs/appearance.md) · [选择与存档](docs/testing/skin-selection.md) · [上线验证](docs/testing/appearance.md) |
| P5 多伙伴分工 | 两名伙伴共用一次英文解析，可单独叫停。固定口令能分配采矿总量、预览一座桥、指定施工者，也能让伙伴轮流通过窄路 | [双伙伴试玩](docs/testing/team.md) · [分矿、搭桥和让路](docs/testing/reservations.md) |

[双客户端验收单](docs/testing/vanilla-clients.md)单独记录原版游戏画面。服务端观察连接无法判断名牌遮挡、皮肤和客户端实际渲染。测试均在本机隔离环境中进行。

## 阅读顺序

| 想了解什么 | 从这里开始 |
| --- | --- |
| 第一次带伙伴下矿 | [入门讲解](docs/MineBot-入门讲解.md) · [英文指令](docs/commands.md) |
| 伙伴何时停手、提醒或求助 | [生存状态和三大定律](docs/survival-status.md) |
| 名字、外观和模型接入 | [外观](docs/appearance.md) · [API Key](docs/api-key.md) |
| 开发与验证 | [技术设计](docs/minebot-v0.3.md) · [分阶段计划](docs/superpowers/plans/2026-12-25-minebot.md) · [开源项目调研](docs/2026-12-25-minebot-github-research.md) |

## 参与开发

开发目标为 Minecraft 26.4、Java 25、Fabric Loader 0.20.1、Fabric API 0.169.4+26.4 和 Carpet 26.4.1。保持在线身份验证和白名单，不给角色授予 OP。测试使用全新世界、模拟模型和假凭据。

主枝 `MainBranch` 保存源码、自动化测试、构建文件、示例配置和文档。每次提交聚焦一项可验证的改动。外部贡献者可从主枝建立短期分支，通过拉取请求提交变更。[参与开发](CONTRIBUTING.md)中列出了复现步骤、测试命令和隐私注意事项。

仅将已验证的发行包作为 GitHub Release 附件发布。世界、日志、私人配置、密钥和外部模组 JAR 均留在本地。

## 许可

本项目代码采用 [MIT 许可](LICENSE)。Minecraft、Fabric、Carpet 和构建工具各自遵循其原有条款。MineBot 为独立社区项目，与 Mojang 或 Microsoft 无隶属关系。
