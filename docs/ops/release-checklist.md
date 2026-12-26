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

2026-12-26 在 Windows 上用 JDK 25、Gradle 9.9.4 和提交 [22419e1](https://github.com/tyuubfjkn/MineBot/commit/22419e120e022dee3885be606c1ff540277b4467) 做了完整构建。下列校验值对应开发版 `0.1.0` 的这次构建。两份文件都与另一份独立源码目录的构建结果相同。

| 文件 | SHA-256 |
| --- | --- |
| `minebot.jar` | `d4cd39f96f74daa511140585f2572b5c76c778fe0f9e3db09311b7552a44f82c` |
| `minebot-admin.zip` | `27d8391c2979d3f88730c00b92caa12bd8f98750accc32c78cc5b6f41f6389c6` |

如果构建时报 `Unreviewed example`，先检查示例内容和换行符。一次旧工作目录里的 `examples/skins.json` 和 `minebot.mixins.json` 仍是 Windows 换行。与同版全新源码生成的 JAR 对照，162 个条目中仅这两份资源的换行不同，编译类逐字节一致。按仓库 `.gitattributes` 恢复 LF 后再构建。不要直接把本地改过的示例摘要填进校验程序。

| 验收项 | 当前证据和待办 |
| --- | --- |
| 自动构建与内容检查 | 174 项主项目测试（含 7 项发行包测试）、37 项工具测试、29 项 MineBot GameTest 和 1 项原版用例全部通过，零跳过。旧报告、重复用例和原版用例失败的模拟报告均未通过复核 |
| 安装路径 | 两套空服都通过普通玩家的上线、跟随状态、急停和下线测试。Linux 普通用户验证了压缩包、[临时向导](setup.md#无特权演练)、模拟请求、服务端启动和停服。管理员系统安装未在本机执行 |
| 行为和性能 | 对照[三场试玩](../testing/acceptance.md)和[五组性能结果](../testing/performance.md)，分别记录已测组合、未测组合、异常和重跑原因。模拟结果单独列出 |
| 数据和回退 | 两套共 10 次启动通过。分别核对卸载后保留的世界变化、重装后恢复的伙伴和安装前备份的独立还原，详见下表 |
| 真人玩家及联网项目 | [两台原版客户端画面](../testing/vanilla-clients.md)、真实皮肤服务、外部模型兼容性与费用均待单独验收。正式服未部署 |

[离线存档故障测试](../../src/gametest/java/dev/minebot/RestoreTest.java)会故意制造无效或缺失的离线记录，用于检查能否阻止错误恢复。在自己的测试服看见 `Missing or invalid companion logout evidence` 时，立即按回退说明保留现场，不能忽略。

本次集成测试的这两条诊断逐条对应故障用例。没有出现档案关闭失败或重复持锁。新 GameTest 工作目录首次读取 `eula.txt` 时有提示。构建还保留了 `LocalSafety` 和 Gradle 的弃用提示，升级游戏或 Gradle 之前仍需复核。

## 单独核对安装与用量

- 两套安装都验证了先改名、再用新昵称上线。模型关闭时，英文自然语言会提示不可用。固定 `{follow}` 进入跟随状态，同一游戏刻的 `{stop}` 能停止。实际行走另见[跟随试玩](../testing/acceptance.md)。
- Ubuntu 子系统内使用普通用户、Java 25 和独立临时目录。核对启动依赖后，在仅监听本机的新世界加载模组，控制台能查到 `ai` 和 `tpa`。正常保存、停服，日志无警告。没有在系统目录安装向导。
- 从 ZIP 解压的管理工具接受隐藏输入，跳过测试时零发送。用本机模拟 HTTPS 服务验证重定向、认证失败、限流、空白回复和超大回复，均保留旧配置。模拟服务刻意迟发错误正文时，客户端先退出，模拟端写回遇到连接已关闭。新服务返回有效回复后才能完成这次带测试的切换。
- 另用向导生成的临时配置启动独立 Java 进程，模拟请求消耗一次游戏额度。每日上限设为一次，第二个进程不能多发。切换端点和单独运行向导测试都未重置游戏用量。

## 在两套隔离世界里卸载再装回

基础组合使用 Fabric API 和 Carpet。另一套加装 Lithium 0.27.1 和 Essential Commands 0.43.0。两套均使用相同校验值的正式模组文件，另放独立的测试探针。全程仅监听本机，保留正版验证和强制白名单，模型关闭。玩家由测试程序接入，使用普通生存权限。每套启动五次，都正常保存、退出。

| 操作 | 基础组合 | 加装两项模组 |
| --- | --- | --- |
| 安装前停服备份 | 32 个世界文件，门关着，铁矿在原处 | 34 个世界文件，门关着，铁矿在原处 |
| 安装后改名、上线、开门、停手、下线 | 门开着，铁矿未动，铁镐损耗 47 | 门开着，伙伴采掉 1 块铁矿，铁镐损耗从 47 变为 48 |
| 移走 MineBot 和绑定配置，重启同一个世界 | 门仍开着，铁矿仍在 | 门仍开着，矿格仍为空气 |
| 另行恢复安装前的完整世界备份 | 门关着，铁矿仍在 | 门关着，铁矿复原 |
| 复制卸载后的世界，再装回原包和原配置 | 门开着，铁矿仍在，铁镐损耗 47 | 门开着，矿格仍为空气，铁镐损耗 48 |

每一步都核对了箱子中 17 个紫水晶碎片、其余空格、模拟玩家的位置和那把损耗 31 的钻石斧。卸载后 `/ai` 不再能由玩家解析，共用模组未替换，离线伙伴文件及其下线记录保留。两套重装后都没有自动出现伙伴。主人用新昵称 MineBot 明确要求上线，观察到空闲、生命 7、饥饿 9，各有一把铁镐。

另按摘要重读 66 个备份文件、6 份旧角色存档、4 份下线记录和 4 组配置。重装前复制时核对过两份世界副本，留存报告只有文件数，无法事后单凭报告还原当时整份世界的摘要。基础组首次启动和加装组还原备份时各出现一次追赶提示，分别落后 55 和 40 刻。十次启动均无错误。

### 重装前先查状态，退出后再登录

另从两套卸载后的世界各取一个副本，复制前固定 40 和 45 个世界文件的摘要。每套只启动一次，模拟主人进入两次。每轮先查 `status` 得到离线，等 20 刻再 `join`，连续观察 101 刻。伙伴保持空闲，没有重放旧任务。两组的主人和伙伴位置、工具、箱子和门均符合原存档。基础组伙伴位置与营地重合，加装组保留了采矿后的新位置和 1 份粗铁。

第一轮主人退出时，伙伴也下线了。第二轮明确让伙伴离开，再次查询得到离线。两份原存档的主人经验均为 0。第一轮末尾为模拟主人加入 37 点经验，重新进入时仍有 37 点，等级 3，升级进度一致。两套副本都在重装前单独放入记录 3 次请求的模拟用量，测试后文件未变。原始卸载测试没有这份文件，无法据此判断旧服卸载时的真实用量。

首次补测时，脚本把同一坐标读成两种不同的容器类型，事后比对失败。保留原结果，统一坐标的存储格式，增加了写出后立即读取、坐标变化和用量变化的测试，再在全新副本执行上述两组。由于隔离网络，两次启动各有 5 条 Minecraft 服务发现警告，没有错误日志。

这次恢复的是安装前的两个新世界，测试未覆盖已有长期档案的服务器迁移、真人背包与经验或真实账单。卸载后已经发生的世界变化会保留。希望退到更早的进度时，需要按[回退步骤](rollback.md)在另一目录恢复同一时间点的完整副本。

## 交付前

- [ ] 只选择上表两份已校验的文件，附上对应的提交、哈希、[依赖与许可](../../THIRD_PARTY_NOTICES.md)、[安装](install.md)、[回退](rollback.md)、[英文指令](../commands.md)及已知限制。不要上传整个构建目录、缓存、外部模组或测试服文件。
- [ ] 核对[无密钥样例](../../src/main/resources/examples)、[模型授权](../api-key.md)、[施工区](../testing/work-zone.md)和[外观说明](../appearance.md)与实际包一致。移除私人标识和调试输出。
- [ ] 有误伤、越权、丢失或复制物品、取消后复活、跨玩家泄露、重复交货、无法安全回退等情况时，停止发布，记录复现步骤，修复后用新包重测。尚未验证的能力逐条保留“未测”标记。
