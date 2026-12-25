# MineBot

MineBot 是面向 Minecraft Java 版的 Fabric 服务端模组。玩家用英文指令指挥自己的生存伙伴。设计目标是让伙伴使用自己的背包和工具，在游戏规则允许的范围内跟随、采铁、交货和搭桥。

**开发中，请只在独立空世界试用。** 当前从 P0 开始验证身份、上线、离线和重登。下列指令展示预期玩法，各阶段的实测范围会随代码更新。

```text
/ai MineBot {join}
/ai MineBot {follow}
/ai MineBot {stop}
```

普通聊天不会给伙伴派任务。固定口令在本地处理。自然语言功能默认关闭，启用后也只能提出有限的动作计划。目标、权限、施工范围和玩家安全由服务端逐步检查。

## 阅读顺序

| 想了解什么 | 从这里开始 |
| --- | --- |
| 第一次带伙伴下矿 | [入门讲解](docs/MineBot-入门讲解.md) · [英文指令](docs/commands.md) |
| 伙伴何时停手、提醒或求助 | [生存状态和三大定律](docs/survival-status.md) |
| 名字、外观和模型接入 | [外观](docs/appearance.md) · [API Key](docs/api-key.md) |
| 开发与验证 | [技术设计](docs/minebot-v0.3.md) · [分阶段计划](docs/superpowers/plans/2026-12-25-minebot.md) · [开源项目调研](docs/2026-12-25-minebot-github-research.md) |

## 参与开发

开发目标为 Minecraft 26.4、Java 25、Fabric Loader 0.20.1、Fabric API 0.169.4+26.4 和 Carpet 26.4.1。保持在线身份验证和白名单，不给角色授予 OP。测试使用全新世界、模拟模型和假凭据。

主枝 `MainBranch` 保存源码、自动化测试、构建文件、示例配置和文档。每次提交聚焦一项可验证的改动。外部贡献者可从主枝建立短期分支，通过拉取请求提交变更。请在报告问题时隐去地址、令牌和真实玩家资料。

仅将已验证的发行包作为 GitHub Release 附件发布。世界、日志、私人配置、密钥和外部模组 JAR 均留在本地。

## 许可

本项目代码采用 [MIT 许可](LICENSE)。Minecraft、Fabric、Carpet 和构建工具各自遵循其原有条款。MineBot 为独立社区项目，与 Mojang 或 Microsoft 无隶属关系。
