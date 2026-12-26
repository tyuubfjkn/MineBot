# MineBot 发布检查表

**开发版，仅用于独立空世界。** 每次候选构建单独记录源码提交、日期、Java 版本、两份文件的 SHA-256、测试结果和未测项。相同的 `0.1.0` 也可能来自不同提交。不能拿早期测试报告中的哈希核对新文件。

## 构建两份发行包

在源码根目录使用 JDK 25 和仓库自带的 Gradle Wrapper。[构建基线](../testing/baseline.md)说明怎样为当前终端选择 JDK。首次构建需准备公开依赖，缓存齐全后可以加 `--offline`。测试使用新世界、模拟服务和假输入。不要在项目里放真实配置、密钥、日志或游戏存档。

**Windows PowerShell**

```powershell
java -version
.\gradlew.bat --console=plain clean build :admin:distZip runGameTest verifyDistribution --rerun-tasks
if ($LASTEXITCODE -ne 0) { throw "Build failed" }
Get-FileHash -Algorithm SHA256 -LiteralPath 'build/libs/minebot.jar','admin/build/distributions/minebot-admin.zip' | Format-List
```

**Linux 终端**

```sh
java -version
./gradlew --console=plain clean build :admin:distZip runGameTest verifyDistribution --rerun-tasks &&
  sha256sum build/libs/minebot.jar admin/build/distributions/minebot-admin.zip
```

`verifyDistribution` 已接入 `check`，会先生成两份文件。单独复核可运行 `./gradlew verifyDistribution`。Windows 把 `./gradlew` 换成 `.\gradlew.bat`。只有整个构建显示 `BUILD SUCCESSFUL` 才继续。

| 本轮证据 | 核对办法 |
| --- | --- |
| 主项目与管理工具测试 | 查看 `build/test-results/test/` 和 `admin/build/test-results/test/` 的 XML。确认测试确实执行，无失败、错误或跳过。专项复测用 `./gradlew :test --tests "*DistributionTest" --rerun-tasks` |
| Fabric GameTest | 本次的 `build/test-results/gameTest/results.xml` 要有 `minebot-gametest:` 用例。原版 `minecraft:always_pass` 单独统计。若构建失败、没有新报告或只有原版用例，暂停发布 |
| 服务端 `build/libs/minebot.jar` | 仅加载服务端入口 `dev.minebot.MineBot`。核对正式编译类、共享协议、资源、未启用的样例和 MIT 许可。禁止夹带管理工具、Gson 副本、测试入口与私有文件 |
| 管理工具 `admin/build/distributions/minebot-admin.zip` | 顶层为 `minebot-admin/`，内有 `bin/minebot`、`lib` 下的管理程序和 Gson 2.15.0、两份许可。检查嵌套 JAR、启动脚本和 [Gson 校验值](../../THIRD_PARTY_NOTICES.md) |
| 两个哈希 | 对照 `verifyDistribution` 输出的两行 SHA-256，按文件名保存完整的 64 位值。第二次干净构建或复制到测试机后再算一次。下载包应对照可信发布记录。任一值不一致先查明原因 |

[发行包测试](../../src/test/java/dev/minebot/release/DistributionTest.java)会在临时副本中加入假密钥、测试入口、世界、日志或被替换的文件。把私人配置误写进源码里的 `examples` 也会导致校验失败。若有意修改默认样例，先核对没有私人数据、模型关闭、未登记角色且未授权施工，再更新[校验程序](../../src/test/java/dev/minebot/release/DistributionVerifier.java)中的样例摘要。发布前仍需人工审查源码及变更。

## 哪些证据已经具备

| 验收项 | 当前证据和待办 |
| --- | --- |
| 自动构建与内容检查 | 2026-12-26 的打包复测通过 161 项主项目测试（含 7 项发行包测试）、37 项工具测试、29 项 MineBot GameTest 和 1 项原版用例。新候选包仍需按上文重跑 |
| 真实安装路径 | 待用同批文件按[安装说明](install.md)复核新空服，关闭模型，确认无 OP 也能上线、跟随、急停和下线。Linux 在普通用户临时目录复核 ZIP 层级、可执行权限与[无特权向导](setup.md#无特权演练) |
| 行为和性能 | 对照[三场试玩](../testing/acceptance.md)和[五组性能结果](../testing/performance.md)，分别记录已测组合、未测组合、异常和重跑原因。模拟结果单独列出 |
| 数据和回退 | 待按[回退说明](rollback.md)记录卸载前后的角色状态和存档摘要、真人物品与区块，再单列重装、完整备份恢复结果 |
| 真人玩家及联网项目 | [两台原版客户端画面](../testing/vanilla-clients.md)、真实皮肤服务、外部模型兼容性与费用均待单独验收。正式服未部署 |

[离线存档故障测试](../../src/gametest/java/dev/minebot/RestoreTest.java)会故意制造无效或缺失的离线记录，用于检查能否阻止错误恢复。在自己的测试服看见 `Missing or invalid companion logout evidence` 时，立即按回退说明保留现场，不能忽略。

## 交付前

- [ ] 只选择上表两份已校验的文件，附上对应的提交、哈希、[依赖与许可](../../THIRD_PARTY_NOTICES.md)、[安装](install.md)、[回退](rollback.md)、[英文指令](../commands.md)及已知限制。不要上传整个构建目录、缓存、外部模组或测试服文件。
- [ ] 核对[无密钥样例](../../src/main/resources/examples)、[模型授权](../api-key.md)、[施工区](../testing/work-zone.md)和[外观说明](../appearance.md)与实际包一致。移除私人标识和调试输出。
- [ ] 有误伤、越权、丢失或复制物品、取消后复活、跨玩家泄露、重复交货、无法安全回退等情况时，停止发布，记录复现步骤，修复后用新包重测。尚未验证的能力逐条保留“未测”标记。
