# MineBot 发布检查表

**先在隔离新世界试用。** 每个目标单独记录源码提交、日期、Minecraft 与 Java 版本、依赖、两份文件的 SHA-256、测试结果和未测项。已验收的版本和限制见[兼容表](../testing/fabric-versions.md)。

## 构建与验包

0.4.0 在本地核验 **模组 JAR 和管理 ZIP 两种产物**。公开的 [v0.4.0-rc.1 预发布](https://github.com/tyuubfjkn/MineBot/releases/tag/v0.4.0-rc.1) 只上传六个 Fabric JAR 及一份 `SHA256SUMS.txt`。管理工具从[源码自行构建](setup.md#构建和安装)，保留在游戏实例外。0.2.0 继续作为稳定版。

在源码根目录用仓库自带的 Gradle Wrapper 和 JDK 25 构建、运行 JUnit 并验包。26.x 游戏和 GameTest 使用 Java 25。1.21.11 游戏和 GameTest 使用 Java 21，无需预览参数，Gradle 还需能找到 Java 21 工具链。具体设置见[构建基线](../testing/baseline.md)。首次构建需下载公开依赖，缓存齐全后可加 `--offline`。测试只用新世界、模拟服务和假输入。不要在项目里放真实配置、密钥、日志或游戏存档。

建议把同一提交分别导出到两个空目录，保持仓库规定的换行符。每份源码都依次验证 26.4、26.4.1、26.3、26.2、26.1.2 和 1.21.11。逐版修改示例中的 `target`，**每个目标都先执行 `clean`，并用 `--no-build-cache` 禁用构建缓存**。单用 `--rerun-tasks` 不能保证清除源码已删除的旧类。

省略 `-Ptarget` 默认构建 26.4。26.4 的输出目录为 `build/`，其他目标为 `targets/<版本>/build/`。管理工具固定在 `admin/build/`。每个目标完成后，先把两份成品、测试报告和校验值按版本另存到源码目录外，再开始下一版。

**Windows PowerShell**

```powershell
$target = '26.4'
$env:MINEBOT_SCALE_TEST = '1'
$output = if ($target -eq '26.4') { 'build' } else { "targets/$target/build" }
java -version
.\gradlew.bat --max-workers=4 --console=plain "-Ptarget=$target" --no-build-cache clean build :admin:test clientProbeJar runGameTest verifyDistribution --rerun-tasks --continue
if ($LASTEXITCODE -ne 0) { throw "Build failed" }
Get-FileHash -Algorithm SHA256 -LiteralPath "$output/libs/minebot.jar",'admin/build/distributions/minebot-admin.zip' | Format-List
```

**Linux 终端**

```sh
target='26.4'
output="targets/$target/build"
if [ "$target" = '26.4' ]
then
  output=build
fi
java -version
MINEBOT_SCALE_TEST=1 ./gradlew --max-workers=4 --console=plain "-Ptarget=$target" --no-build-cache clean build :admin:test clientProbeJar runGameTest verifyDistribution --rerun-tasks --continue &&
  sha256sum "$output/libs/minebot.jar" admin/build/distributions/minebot-admin.zip
```

`verifyDistribution` 已接入 `check`，会生成目标 JAR 和管理工具 ZIP。只有整个构建显示 `BUILD SUCCESSFUL` 才继续。**下面两条命令仅供排错。** 筛选测试会覆盖同一位置的完整测试报告，并可能重新生成成品。排错后重新执行上方完整构建命令，再核对报告与校验值。沿用同一目标和上面的变量，Linux 将 `.\gradlew.bat` 换成 `./gradlew`。

```powershell
.\gradlew.bat "-Ptarget=$target" verifyDistribution
.\gradlew.bat "-Ptarget=$target" :test --tests "*DistributionTest" --rerun-tasks
```

## 核对本轮报告与成品

| 本轮证据 | 核对办法 |
| --- | --- |
| 主项目与管理工具测试 | 查看 `$output/test-results/test/` 和 `admin/build/test-results/test/` 的 XML。确认测试确实执行，无失败、错误或跳过 |
| Fabric GameTest | 查看本轮 `$output/test-results/gameTest/results.xml`。对照[验收表](../testing/survival-0.4.md#构建与文件校验)核对 `minebot-gametest:` 用例数量，检查无缺项、重复、跳过、失败或错误。必须包含 `minebot-gametest:boot_test_server_only_boot`，它检查独立服环境及游戏、Loader、Fabric API、Carpet 和 MineBot 版本。原版 `minecraft:always_pass` 单独统计。缺少新报告或有异常时暂停发布 |
| 两端通用 `$output/libs/minebot.jar` | 对照[目标锁文件](../../gradle/targets/)核对 `fabric.mod.json` 的游戏和依赖版本、公共入口 `dev.minebot.MineBot` 和客户端入口 `dev.minebot.client.MineBotClient`。核对 Mixin 清单与注入签名、生产类、共享协议、资源、未启用的样例和 MIT 许可 `LICENSE-minebot`。禁止夹带管理工具、Gson 副本、测试入口与私有文件 |
| 命名空间 | 26.x 用 `official`。1.21.11 先核对开发包与原始生产类、资源，再对照独立重映射的参考包逐项核对最终字节。只取 `remapJar` 生成的 `intermediary` 成品 |
| 管理工具 `admin/build/distributions/minebot-admin.zip` | 顶层为 `minebot-admin/`，内有 `bin/minebot`、`lib/admin-0.4.0.jar` 和 Gson 2.15.0、两份许可。检查嵌套 JAR、启动脚本和 [Gson 校验值](../../THIRD_PARTY_NOTICES.md) |
| 两次独立构建 | 按目标逐一比较两份源码各自构建的 JAR 和管理 ZIP 的字节数、SHA-256，并核对 `verifyDistribution` 输出的两行完整摘要。任一值不同就暂停发布，查明原因。复制到测试机后再验一次。下载包另与可信发布记录核对 |

0.4.0 的放行核对按[生存设计第 6 节](../superpowers/specs/2027-01-01-minebot-survival-design.md#6复测与交付条件)执行。

1. 用 0.3.0 生成隔离双伙伴样本。退出后备份完整世界，在**打开副本前**核对主人、登记顺序、登记 UUID、身体 UUID、内部名和退出记录。加载后、伙伴下线后和世界关闭后再与原记录比对。检查名额、昵称、冻结顺序、背包槽位和标记方块。重启 0.4.0 复核新状态，按[完整回退](rollback.md)另取一份升级前备份验证回退。另在临时世界[反复降额和解冻](../testing/survival-0.4.md#12111-调整名额时的存档冲突)，确认保存成功后才报告冻结，失败时保留旧上限。现役世界不参加。
2. 复现主人受伤、死亡和同连接重生。检查身体、背包、跟随、待命与急停，以及旧施工授权、交货记录与迟到回复。核对拒绝越权、兼容旧指令、伤害分流和死亡画面期间访客看到的名牌。分别测试双方先后死亡、同时争用重生锚、记录缺失和极限死亡。
3. 检查 `MINEBOT_SCALE_TEST=1` 已传给实际运行的进程，核对 `MBScale` 的决策数、移动人数和复活记录。每版在安全且已加载的出生点至少测 20 次，全部自动复活，至少 95% 在 1 秒内，另列 p95 和最大用时。正常游戏速度的单人世界与加速 GameTest 分列。常规 GameTest 即使跳过规模场景也可能显示通过。
4. 分开记录单人房主、模拟局域网访客、回环空服和没有 MineBot 的远端世界。反复切换两个临时世界，核对断线后旧动作停止、任务隔离、退出记录和再次召回。仿真模型的回复耗时不能作为付费服务的速度承诺。把双正版观察和真实模型质量列为独立验收项。
5. 核对发布清单恰好包含六个逐版命名的 JAR 摘要。记录制品对应源码提交，文档后续提交另列。比较源码、依赖和构建输入，若有变动必须重建并复测受影响项目。

`clientProbeJar` 只生成隔离测试用的探针。用同一份目标成品分别检查主菜单、新单人世界、切档、挖掘搭桥、面板、模拟模型、局域网权限、访客加入、本机独立空服和基础性能。记录启动时的模组组合、版本不匹配时的提示、存档和回退结果。模拟连接、真人联机和[双端画面](../testing/vanilla-clients.md)分开记录。

以 26.4 为例，`build/libs/minebot.jar` 改名为 `minebot-0.4.0+mc26.4-fabric.jar` 后摘要应一致。按最终源码重建各目标，与相应游戏验收记录比对。若成品变化，重测受影响场景。

[发行包测试](../../src/test/java/dev/minebot/release/DistributionTest.java)会在临时副本中加入假密钥、测试入口、世界、日志或被替换的文件。把私人配置误写进源码里的 `examples` 也会导致校验失败。若有意修改默认样例，先核对没有私人数据、模型关闭、未登记角色且未授权施工，再更新[校验程序](../../src/test/java/dev/minebot/release/DistributionVerifier.java)中的样例摘要。发布前仍需人工审查源码及变更。

## 哪些证据已经具备

用 [0.4.0 生存验收](../testing/survival-0.4.md)中的源码提交、目标和 SHA-256 识别本轮成品。旧版记录见 [A0–A6](../testing/agent-0.3.md)和 [26.4 客户端记录](../testing/client-26.4.md)。以下历史结果仅适用于各自的提交和文件。

### 历史记录 · 0.1.0 独立服

**本次候选构建**　用 Windows、JDK 25、Gradle 9.9.4 和提交 [10aa14e](https://github.com/tyuubfjkn/MineBot/commit/10aa14e5f2b80f3b74487478b9eed0fe1529dc9c) 在干净的构建目录编译。开发版号仍为 `0.1.0`。请按校验值识别文件。

| 本次文件 | SHA-256 |
| --- | --- |
| `minebot.jar` | `2d939157b6283e5d5a3e98109e1986883d64307b39c647e61e0919e72332357d` |
| `minebot-admin.zip` | `37c3cf9a6c5e6ae016861764747a3d953166f3d7efcddd1050ba575560670291` |

179 项主项目测试（含 7 项发行包测试）、37 项管理工具测试、30 项 MineBot GameTest 和 1 项原版用例通过，无失败、错误或跳过。另将过期报告、重复用例和原版用例失败等情况送入报告检查程序，均如期拒绝。

[前一轮的采矿回归测试](https://github.com/tyuubfjkn/MineBot/commit/fd3b28769f10a4990d5868e2daded9ee9e0c40d2)覆盖了挖掉第一块矿、尚未捡起粗铁的时刻。在隔离副本里故意把安全检查移到拾取后，这条测试抓到了仍在运行的采矿任务。恢复原检查顺序再跑，当时的 247 项全部通过。

本次修复了[同一任务有多处危险时的提醒](../testing/acceptance.md#同一条指令里有两处危险)。先用相同的游戏测试复现 7 处差异，再让修改后的伙伴逐块检查、按玩家去重，所有断言通过。之后在两套模组组合中共复测 10 场，12 人次全部收到对应提醒。服务端文件已变化，管理工具保持原校验值。

游戏测试有意制造两次档案写入失败和两次下线记录异常。逐项核对后，四条报错都能对应到各自的测试。另有 13 组反例检查，验证程序会拒绝少报、错报或意外多出的诊断。在自己的空服里遇到类似报错仍需保存现场，按[回退步骤](rollback.md)排查。新测试目录首次读协议文件时有提示，游戏接口和构建工具仍有弃用提示。

在 Linux 普通用户的临时环境中核对了 50 个依赖文件。独立测试服只监听本机，能找到 `ai` 和 `tpa`，保存并正常停止，未记录警告。用本地模拟服务测试[设置向导](setup.md#无特权演练)的隐藏输入、跳过验证、替换密钥和失败后保留旧文件。跳过时发送 0 次。迟发错误正文时，曾在模拟端观察到连接先被关闭，复测通过。两个包的权限检查见[测试说明](../testing/setup.md)。未执行需要管理员权限的系统安装。

两台原版客户端的同屏可见性、头顶文字与皮肤渲染按[独立清单](../testing/vanilla-clients.md)验收。未连接在用服务器、真实模型或公共皮肤服务。

### 卸载会保留哪些变化

在两个新世界各做五次启动。基础组装有 Fabric API 和 Carpet，另一组额外加载 Lithium 0.27.1 和 Essential Commands 0.43.0。两组都先关服备份，再安装、移除、另行还原安装前的备份，最后用移除后的副本重装。十次启动都核对了箱里的 17 个紫水晶碎片和玩家手中损耗 31 的钻石斧。

| 操作 | 基础组 | 加装组 |
| --- | --- | --- |
| 安装前备份 | 31 个世界文件，门关着，矿石还在 | 34 个世界文件，门关着，矿石还在 |
| 安装后操作 | 开门，保留铁矿 | 开门并挖掉一块铁矿 |
| 只移除 MineBot | 门仍打开，矿石还在 | 门仍打开，铁矿仍缺一块 |
| 另处还原安装前备份 | 门关着，矿石还在 | 门关着，矿石恢复 |
| 用卸载后的副本重装并主动上线 | 生命 7，饥饿 9，铁镐损耗 47 | 生命 7，饥饿 9，铁镐损耗 48 |

逐一核对了两份备份里 65 个世界文件的摘要，十次启动均无警告。**要撤销世界变化，请按[回退步骤](rollback.md)还原备份。** 单独移走模组会保留玩家和伙伴已经做过的事。

另外从卸载后的两个世界各取一份副本，逐一核对了复制前后的 40 和 45 个世界文件。每组模拟主人登录两轮。先查到伙伴离线，等 20 刻再发上线口令。每轮伙伴都连续空闲 101 刻，没有重做旧任务。加装组保留 1 份粗铁，基础组仍为 0 份。第一轮主人退出时伙伴跟着下线，第二轮伙伴先离开。两组主人都保留了第一轮加入的 37 点经验，模拟用量文件仍是 3 次请求。两次补测启动各有 5 条离线服务发现警告。

## 历史交付包

上轮服务端文件的 SHA-256 为 `bb62c9b9dfb6e8fde5944b58eb63be28b6951010c34caa03887aef79b6055268`，来自 [a606cd7](https://github.com/tyuubfjkn/MineBot/commit/a606cd70eedb82d3888255ebed235751039b89d9)。它在连挖时能安全停手，但可能漏掉第二处危险下的玩家，或发出另一种危险的警告。[上轮检查表](https://github.com/tyuubfjkn/MineBot/blob/b7e7bbb909ab259c0b54ff0b108b04d5caea4f8b/docs/ops/release-checklist.md)保留了当时的记录。

以下记录保留用于对照，旧版校验值和测试次数不计入本次结果。特别是旧版在[滴水石与井底玩家的测试](../testing/acceptance.md#伙伴何时停手)中发生过误伤。请勿继续使用旧包。

2026-12-26 在 Windows 上用 JDK 25、Gradle 9.9.4 和提交 [22419e1](https://github.com/tyuubfjkn/MineBot/commit/22419e120e022dee3885be606c1ff540277b4467) 做了完整构建。下列校验值对应开发版 `0.1.0` 的这次构建。两份文件都与另一份独立源码目录的构建结果相同。

| 文件 | SHA-256 |
| --- | --- |
| `minebot.jar` | `d4cd39f96f74daa511140585f2572b5c76c778fe0f9e3db09311b7552a44f82c` |
| `minebot-admin.zip` | `27d8391c2979d3f88730c00b92caa12bd8f98750accc32c78cc5b6f41f6389c6` |

如果构建时报 `Unreviewed example`，先检查示例内容和换行符。一次旧工作目录里的 `examples/skins.json` 和 `minebot.mixins.json` 仍是 Windows 换行。与同版全新源码生成的 JAR 对照，162 个条目中仅这两份资源的换行不同，编译类逐字节一致。按仓库 `.gitattributes` 恢复 LF 后再构建。不要直接把本地改过的示例摘要填进校验程序。

| 验收项 | 当时的证据和待办 |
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

- [ ] 每个目标只交付本轮通过构建和运行验收的模组 JAR。上传六份 JAR 和 `SHA256SUMS.txt` 后核对每份摘要，管理 ZIP 只在本地验证。预发布说明写明对应的提交、[依赖与许可](../../THIRD_PARTY_NOTICES.md)、[安装](install.md)、[回退](rollback.md)、[英文指令](../commands.md)及已知限制。不要上传 `devlibs/`、`reference/`、测试探针、映射、游戏、外部模组、缓存或测试服文件。
- [ ] 核对[无密钥样例](../../src/main/resources/examples)、[模型授权](../api-key.md)、[施工区](../testing/work-zone.md)和[外观说明](../appearance.md)与实际包一致。移除私人标识和调试输出。
- [ ] 有误伤、越权、丢失或复制物品、取消后复活、跨玩家泄露、重复交货、无法安全回退等情况时，停止发布，记录复现步骤，修复后用新包重测。尚未验证的能力逐条保留“未测”标记。
