# MineBot 生存任务验收

**当前为开发版。** 2026-12-26 已完成下列自动化复测。同一构建的独立服试玩 A、B、C 和[五组性能对照](performance.md)待测。真实模型服务、外部皮肤服务和[两台原版客户端的画面](vanilla-clients.md)分开验收。

## 这次验证了什么

Minecraft Java 26.4、Temurin 25.0.5.1+2、Fabric Loader 0.20.1、Fabric API 0.169.4+26.4、Carpet 26.4.1+v261219。MineBot 0.1.0 服务端 JAR 的 SHA-256 为 `8654c3ce2510d6831c14d40227613b87b693448ac0fb0ff5b15030107e6e1d90`。

| 自动化检查 | 本轮结果 |
| --- | --- |
| 主项目 JUnit | 124 项通过。含[分位数、计数和任务时点](../../src/test/java/dev/minebot/metrics/RunStatsTest.java)、[慢回复及超时补试](../../src/test/java/dev/minebot/model/PendingRequestsTest.java)、[本机模拟 HTTPS](../../src/test/java/dev/minebot/model/ModelClientTest.java)和[多人拆分](../../src/test/java/dev/minebot/team/DispatcherTest.java) |
| 服主设置工具 | 10 项通过 |
| Fabric GameTest | 26 项 MineBot 用例和 1 项原版用例通过。含离线采矿交货、停手后旧输入失效、旁人保护、换块失效、换肤重登和双伙伴分工 |
| 发行包检查 | 仅注册服务端入口，包内未发现 GameTest、测试类和管理工具 |

[英文整趟测试](../../src/gametest/java/dev/minebot/EnglishTripTest.java)在隔离世界发出 13 条指令，其中 4 条进入模拟解析。两趟分别在安静环境和周围有生物、主人移动时完成，每趟原矿消失 3 块、铁镐耐久消耗 3 点、主人得到 3 份粗铁。另两趟分别在回复前喊停和提前移除原矿，均无伙伴采掘或交付。统计得到 4 个任务，2 个完成、1 个取消、1 个失败，3 次返回、2 次首动作、4 次结束。模型在进程内模拟，HTTP 发送为零。`status` 和 `Why did you stop?` 各自必须收到新消息。

[短桥测试](../../src/gametest/java/dev/minebot/BridgeTest.java)核对了补料续作仍算一个任务，未确认时没有首动作。另一次中途喊停和一次完整搭桥各只记一次首动作，完整搭桥实际放置 3 块、消耗 3 块。[外观测试](../../src/gametest/java/dev/minebot/AppearanceTest.java)检查重登和晚加入时发出的玩家列表标记、帽子图层和签名纹理。客户端最终显示仍待观察。

## 如何复测

在项目根目录准备好[基线环境](baseline.md)和已缓存的依赖。用 PowerShell 执行以下命令。

```powershell
.\gradlew.bat --offline --console=plain :test --tests "*RunStatsTest" --rerun-tasks
.\gradlew.bat --offline --console=plain clean build :admin:test runGameTest
Get-FileHash build/libs/minebot.jar -Algorithm SHA256
```

检查命令退出码和本次生成的 `build/test-results/test/`、`admin/build/test-results/test/`、`build/test-results/gameTest/results.xml`。把跳过、失败、超时和缺失的报告单列。每次发现误伤、越权改动、物品复制、重复交货、取消后重新开工或向其他玩家泄露信息，都要保留脱敏复现步骤、版本和物品变化，修复后再测。

## 独立测试服试玩清单

仅用新建的隔离世界，保持正版验证和白名单。主人、旁观者和伙伴都无 OP。按[第一次上线](first-join.md)和[施工区域](work-zone.md)准备安全营地、三块可见连通铁矿和搭桥边沿。每场记录初末物品、工具耐久、位置、生命和等级。测试用昵称可按本地配置替换，保留指令里的花括号。

| 场次 | 操作和核对方法 |
| --- | --- |
| A · 关闭模型 | 按[离线任务](offline-trip.md)上线、改名、绕墙、等待、返回、急停，再采铁、撤退、交货。核对旧名和旁观者都不能发令，重复交货无新增掉落。有人挡矿时停手并警告。按[短桥](bridge.md)分别测三格确认、五格预览后喊停、超时、缺三块时只求助一次。补齐后用 `/ai MineBot {resume}`，重新确认前不消耗。重登后核对物品和任务 |
| B · 同一句英文 | 按[英文整趟流程](english.md)接入本机模拟服务。分别测延迟 20 秒后返回、等待时喊停和原矿被采走。核对背包、落地物、停止原因以及每次实际发送数。另测网络故障补试和要求澄清，按[统计口径](performance.md)分别记录批次、任务和发送次数 |
| C · 外观与多人 | 按[双伙伴流程](team.md)分别选两套模拟皮肤，核对重登和单独重置。用同一句英文分派采矿和跟随，在等待中、开工后分别只停采矿者，确认另一位继续跟随。再执行 `/ai all {stop}`。正常批次只发一次，名单含未授权伙伴时零发送。皮肤服务请求另记 |

每场保留成功、失败、取消、超时、澄清及未结束数量。对照实际世界和背包逐项查错，只有确认玩家拾取的物品才计入实收。口令和验收步骤可对照[英文指令表](../commands.md)。
