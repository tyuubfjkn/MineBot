# 参与 MineBot

复现问题时请用本机临时空世界。关闭模型也能检查角色、指令和急停。先看[首次上线](docs/testing/first-join.md)和[构建环境](docs/testing/baseline.md)。

## 报告问题

记录 Minecraft、Java、Fabric Loader、Fabric API、Carpet 和 MineBot 版本，写清做了什么、期待什么和实际发生了什么。比如测试急停时，分别记录停止后有没有新的输入、是否还有惯性、地面和背包是否变化。多人场景标注由哪一方观察。

公开问题里请用示例昵称代替真实账号。不要贴 API Key、完整请求、服务器地址、玩家 UUID、白名单、世界存档或未经检查的日志。涉及账号或物品安全时，先在隔离副本停止相关操作，保留备份，按[安全问题反馈](SECURITY.md)选择私下报告渠道。

## 提交改动

默认分支是 `MainBranch`，维护者在这里保存源码、测试、构建脚本、无密钥样例和文档。外部贡献者可以从最新主枝建立临时分支，完成一个改动后向 `MainBranch` 提交拉取请求。说明改动影响了哪个行为，附上失败复现和修复后的结果。流程可参考 [GitHub Flow](https://docs.github.com/en/get-started/using-github/github-flow)。

在 JDK 25 环境下运行以下命令。首次构建需要下载依赖。

```powershell
.\gradlew.bat clean build :admin:test :admin:distZip runGameTest verifyDistribution --rerun-tasks
```

Linux 和 macOS 使用 `./gradlew`。核对本次测试的名称、结果和进程退出码。原版自带的通过示例不计入 MineBot 的测试数量。改动客户端可见行为时，请区分[游戏内双端观察](docs/testing/vanilla-clients.md)和服务端发包检查。使用测试服务与虚构凭据验证模型故障，报告请求次数和实际动作。

保持正式模组与测试入口分离。不要提交运行目录、缓存、存档、私有配置、外部模组 JAR 或生成的安装包。新增依赖时说明来源、版本、用途和许可。
