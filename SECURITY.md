# MineBot 安全问题反馈

请对照[兼容表](docs/testing/fabric-versions.md)，注明客户端和服务端各自的 Minecraft 完整版本、实际安装的 MineBot JAR 文件名及 SHA-256。自行构建时请附上提交号。另请注明 Java、Fabric Loader、Fabric API、Carpet 和其他相关模组的版本。

## 先分清反馈渠道

普通操作问题请按[参与说明](CONTRIBUTING.md)提供最短的脱敏复现步骤。若发现其他玩家能指挥你的伙伴、越权改动方块、重复领取物品、看见私密信息，或有意外的模型请求和扣费，请先保留证据，避免在公开 Issue、讨论和拉取请求中发布细节。

按 [GitHub 私下报告问题的说明](https://docs.github.com/en/code-security/how-tos/report-and-fix-vulnerabilities/report-privately)查看仓库的安全页面。如果有 `Report a vulnerability` 按钮，请使用该表单。若没有这个入口，可以只发一条“请提供私下报告安全问题的方式”的公开 Issue，等确认了渠道后再私下提交详情。

## 私下报告时提供什么

- 说明是在单人、开放到局域网的世界还是独立服中遇到问题。注明操作者是房主、局域网访客、独立服绑定的主人还是其他玩家，以及哪一端装了 MineBot。
- 说明模型功能是否开启，问题发生在上线、执行、交货还是退出时。
- 使用虚构名称和物品数量描述预期与实际结果。能在独立空世界中安全复现时，注明所用口令和权限关系。
- 只摘录直接相关并已脱敏的几行信息。请勿提供 API Key、登录凭据、玩家 UUID、IP、真实世界坐标、完整模型请求、原始存档或整份日志。

需要重新设置服务商凭据时请看[服主设置说明](docs/api-key.md)。测试和排查请使用独立副本，保留原始存档。
