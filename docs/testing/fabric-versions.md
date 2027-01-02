# MineBot 0.5.0 · Fabric 版本和验收范围

[单机上手](singleplayer.md) · [指令表](../commands.md) · [独立服安装](../ops/install.md) · [0.5.0 实测与文件摘要](interaction-0.5.md)

## 我该选哪个包

在启动器里确认 **Minecraft Java 版的完整版本号**，选下表中对应的一行。[v0.5.0-rc.1 预发布](https://github.com/tyuubfjkn/MineBot/releases/tag/v0.5.0-rc.1) 对应包内版本 0.5.0，附件为六个 Fabric JAR 和 `SHA256SUMS.txt`。每个实例只放一个 MineBot。文件名是 `minebot-0.5.0+mc<游戏版本>-fabric.jar`，例如 26.4 就用 `minebot-0.5.0+mc26.4-fabric.jar`。六个目标都用 **Fabric Loader 0.20.1**，在启动器里选择。Fabric API、Carpet 和 MineBot 放进该实例的 `mods` 目录。表内链接指向依赖发布位置。右侧锁文件列出完整版本、Carpet 文件名和校验值。

| Minecraft | 运行 Java | Fabric API | Carpet | 依赖锁 |
| --- | ---: | --- | --- | --- |
| 26.4 | 25 | [0.169.4+26.4](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.169.4%2B26.4/) | [26.4.1+v261219](https://github.com/gnembon/fabric-carpet/releases/tag/v26.4.1) | [26.4.properties](../../gradle/targets/26.4.properties) |
| 26.4.1 | 25 | [0.169.4+26.4.1](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.169.4%2B26.4.1/) | [26.4.1+v261219](https://github.com/gnembon/fabric-carpet/releases/tag/v26.4.1) | [26.4.1.properties](../../gradle/targets/26.4.1.properties) |
| 26.3 | 25 | [0.170.0+26.3](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.170.0%2B26.3/) | [26.3+v260915](https://github.com/gnembon/fabric-carpet/releases/tag/v26.3) | [26.3.properties](../../gradle/targets/26.3.properties) |
| 26.2 | 25 | [0.161.2+26.2](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.161.2%2B26.2/) | [26.2+v260616](https://github.com/gnembon/fabric-carpet/releases/tag/v26.2) | [26.2.properties](../../gradle/targets/26.2.properties) |
| 26.1.2 | 25 | [0.155.5+26.1.2](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.155.5%2B26.1.2/) | [26.1+v260402](https://github.com/gnembon/fabric-carpet/releases/tag/v26.1) | [26.1.2.properties](../../gradle/targets/26.1.2.properties) |
| 1.21.11 | 21 | [0.141.7+1.21.11](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.141.7%2B1.21.11/) | [1.4.194+v251223](https://github.com/gnembon/fabric-carpet/releases/tag/1.4.194) | [1.21.11.properties](../../gradle/targets/1.21.11.properties) |

单人世界和局域网房主使用同一套依赖，原房主可以在关闭作弊时指挥伙伴。访问已安装 MineBot 的独立服时，[服主](../ops/install.md)负责配置绑定与自助创建权限，玩家客户端选装。在未安装模组的服务器上不会生成本地伙伴。

在下载目录打开 PowerShell，按实际文件名执行下面两行。第一行是本机计算结果，第二行查同名文件的发布摘要。核对完整 64 位十六进制值，也可对照[0.5.0 发行包校验值](interaction-0.5.md#发行包校验值)。Linux 可在同一目录用 `sha256sum` 核对所选文件。摘要不符或找不到对应行，先不要安装。

```powershell
Get-FileHash -Algorithm SHA256 -LiteralPath '.\minebot-0.5.0+mc26.4-fabric.jar' | Select-Object -ExpandProperty Hash
Select-String -LiteralPath '.\SHA256SUMS.txt' -SimpleMatch 'minebot-0.5.0+mc26.4-fabric.jar'
```

**不要混用相邻版本。** 进入旧存档前，退出游戏并备份整个世界、伙伴数据、配置和原模组。把旧包移出 `mods` 再安装新包。退回 0.4.0 要[恢复同一时间点的完整备份](../ops/rollback.md)。不要用不同游戏版本交替打开同一个原始存档。

## 0.5.0 验收范围

[交互与模式验收](interaction-0.5.md)列出各版成品、测试结果和未测项。下方历史记录只适用于对应版本。

## 0.4.0 验收范围

六版均通过[构建、测试与验包](survival-0.4.md#构建与文件校验)。详见[复活用时](survival-0.4.md#伙伴死亡后多久能回来)、[客户端、迁移与联机](survival-0.4.md#客户端迁移与联机)和[测试局限](survival-0.4.md#环境和未测范围)。下方 0.3.0 和 0.2.0 的表格只对应当时的文件，不能用来核验 0.4.0。

## 0.3.0 实测结果

2026-12-28，Windows x64，Gradle 9.9.4，Fabric Loom 1.20.2。按[构建基线](baseline.md)逐版构建和验包。主项目测试包括发行包检查。游戏测试区分 MineBot 用例与原版用例。各版本重复运行相同的管理工具测试。下表统计最终通过的用例。调整采矿场地后各目标均实跑了[规模测试](agent-0.3.md#六版压力复测)，不把早期未启用的压力场景计作已验证。

| Minecraft | 模组测试 | 管理工具 | 游戏测试 | 客户端场景 | 独立服启动与重启 | 资源索引 |
| --- | ---: | ---: | ---: | ---: | --- | --- |
| 26.4 | 458 | 37 | 32 + 1 | 8/8 | 通过 | 36 |
| 26.4.1 | 458 | 37 | 32 + 1 | 8/8 | 通过 | 36 |
| 26.3 | 458 | 37 | 32 + 1 | 8/8 | 通过 | 36 代 34 |
| 26.2 | 460 | 37 | 32 + 1 | 8/8 | 通过 | 36 代 32 |
| 26.1.2 | 460 | 37 | 32 + 1 | 8/8 | 通过 | 36 代 30 |
| 1.21.11 | 490 | 37 | 32 + 1 | 8/8 | 通过 | 29，修订不同 |

**每版八个客户端场景。** 使用上表对应的真实游戏客户端和合成身份，启动正式模组加一份独立测试探针。按发行包校验值核对每次启动的文件。每版的八项均单独创建测试目录。

| 入口 | 确认的行为 |
| --- | --- |
| `tab` | 普通指令包、按权限补全、角色名与操作同名时仍按位置解析 |
| `smoke` | 逐步检查面板与模型设置。对两位伙伴下达暂停急停，恢复后的第一刻均已停手 |
| `hardcore` | 极限模式死亡后重开世界。登记仍占 1 位，没有复活或重复掉落 |
| `survival` | 挖矿、物资与玩家现场安全检查 |
| `anchor` | 两人同刻死亡，最后一格重生锚只扣一次，另一人回到世界出生点，再观察 40 刻 |
| `natural` | 自然地形落脚与主人换维度，拒绝跨维度跟随 |
| `full` | 生存存档、访客权限和切换模式。在两份独立世界之间往返 10 轮 |
| `remote` | 进入本机 `mods` 为空的 Fabric 服，无 MineBot 控件或注册频道，原版补全可用 |

另用各版独立服验证控制台修改名额、拒绝 256、保存退出和重启读取。26.4 追加旧档迁移、完整回退、同名外服指令、死亡顺序反转、额外模组和客户端帧时间测试。详见[26.4 记录](client-26.4.md)及[A0 至 A6 验收](agent-0.3.md)。这些追加场景没有外推到其他版本。

**边界。** 测试使用新建世界和本机回环地址，局域网访客使用内存连接。没有连接现役服，没有付费模型、双正版客户端或真实公网测试。表内 “36 代 34” 表示测试机使用已安装的索引 36 替代目标 34，其他同理。1.21.11 的索引编号一致，但文件摘要不同。资源回退仅涉及测试客户端的素材，游戏代码和模组依赖仍使用对应版本。未逐个核验语言、贴图和音效。

## 0.3.0 发行包校验值

[变更记录](../../CHANGELOG.md) · [最终源码与探针](https://github.com/tyuubfjkn/MineBot/tree/8aa20a5c35c288b9001d321f5f296d75bddf3c46) · [发布检查表](../ops/release-checklist.md)

整体验收发现两个需要修复的运行问题，分别涉及插话后误恢复采矿、角色写盘与名额修改同时发生。修复后重新构建六版，表内均为修复后的实测结果。每个目标均用该版同一份测试探针完成验收，迁移测试的建档和回退阶段使用 0.2.0 旧包。探针单独加载，不随玩家包分发。

| 成品名 | 字节 | SHA-256 |
| --- | ---: | --- |
| `minebot-0.3.0+mc26.4-fabric.jar` | 636,598 | `5b83998efc3e94f582563dba5c4820a64ddd7d8b74ce795e19dbc42f222e8589` |
| `minebot-0.3.0+mc26.4.1-fabric.jar` | 636,598 | `368a85c1a6e65c523eba8b461d882642c1ecad0718f649f512c50ffd319df3b3` |
| `minebot-0.3.0+mc26.3-fabric.jar` | 636,477 | `21c58546324f7fa199329cc5edcd364499d3280649d1932929e76c2df9ae44ea` |
| `minebot-0.3.0+mc26.2-fabric.jar` | 637,771 | `ba77438aab1ea672080360edbf1d778e450ba930a10ae08e0b4638f965f5629a` |
| `minebot-0.3.0+mc26.1.2-fabric.jar` | 637,706 | `30989afebd25a78b6ed4ce93c79131a11bc19d2972fa8634c437ce0b729c7afb` |
| `minebot-0.3.0+mc1.21.11-fabric.jar` | 640,820 | `623e595403d6abefdc48da7614935b3e458e61e03c9435063dcd92ffb2476c00` |

管理工具 `minebot-admin.zip` 独立打包，SHA-256 为 `ac78b93865558d97e7f6bb6bc8713502ad9bb98e5712be61b7418871e0252dde`。工具不放入 `mods`。表格记录本次已验收文件，公开下载请以 [GitHub Releases](https://github.com/tyuubfjkn/MineBot/releases) 的实际版本为准。

## 从源码构建

默认使用 26.4。构建、单元测试和验包需要 JDK 25。运行 1.21.11 的游戏测试还要让 Gradle 找到 JDK 21，可用 `.\gradlew.bat -q javaToolchains` 查看。游戏本身使用表内的 Java 版本，无需启用预览特性。在 Windows PowerShell 中可运行下列命令。

```powershell
$env:MINEBOT_SCALE_TEST = '1'
.\gradlew.bat clean build :admin:test clientProbeJar runGameTest verifyDistribution --rerun-tasks
.\gradlew.bat "-Ptarget=1.21.11" clean build :admin:test clientProbeJar runGameTest verifyDistribution --rerun-tasks
```

其他版本把第二条 Gradle 命令中的版本号换为目标即可。Linux 和 macOS 使用 `./gradlew`。26.4 的成品是 `build/libs/minebot.jar`，其他目标为 `targets/<版本>/build/libs/minebot.jar`。文件名相同，安装前请核对构建时的游戏版本和校验值。1.21.11 的发行包已经重映射到 Fabric 的 intermediary 命名空间。开发产物、测试用探针和管理工具都不能放进游戏的 `mods` 目录。

构建命令不会替你完成表中的全部客户端体验测试。请另按[发布检查表](../ops/release-checklist.md)用隔离实例验收发行包，并核对本次输出的摘要。

## 仅评估的更早版本

以下两版仅做移植评估，**目前均不支持**。尚未完成 MineBot 构建和游戏验收，没有可安装的发行包。

| 游戏 | 运行环境和可查的依赖 | 继续移植前需要解决的事 |
| --- | --- | --- |
| 1.21.1 | [Java 21、Gson 2.10.1](https://piston-meta.mojang.com/v1/packages/467f556e32880aa59b8eb2d209e83d96202cf94a/1.21.1.json) · [Fabric API 0.116.19+1.21.1](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.116.19+1.21.1/) · [Carpet 1.4.147](https://github.com/gnembon/fabric-carpet/releases/tag/1.4.147) | 可先评估复用 1.21.11 的 Java 21 构建流程。[Carpet 的 `respawnFake`](https://github.com/gnembon/fabric-carpet/blob/1.4.147/src/main/java/carpet/patches/EntityPlayerMPFake.java#L115) 接收四个参数。仍须核验重生前后的 UUID 绑定，以及 [`writeCompressed` 写入 `Path`](https://maven.fabricmc.net/docs/yarn-1.21.1+build.3/net/minecraft/nbt/NbtIo.html) 前能否准确识别存档错误。 |
| 1.20.1 | [Java 17、Gson 2.10](https://piston-meta.mojang.com/v1/packages/7d22ec1fc932b4fcd0606ad7d076e47c31bb98c9/1.20.1.json) · [Fabric API 0.92.13+1.20.1](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.92.13+1.20.1/) · [Carpet 1.4.112](https://github.com/gnembon/fabric-carpet/releases/tag/1.4.112) | 若保留 Java 17，需替换 `List.getFirst()` 等新版接口。[假人重生只接收三个参数](https://github.com/gnembon/fabric-carpet/blob/1.4.112/src/main/java/carpet/patches/EntityPlayerMPFake.java#L102)，[`writeCompressed` 使用 `File`](https://maven.fabricmc.net/docs/yarn-1.20.1+build.10/net/minecraft/nbt/NbtIo.html)。需改写重生和存档挂钩，验证死亡后物品不会重复、存档失败时不会再次生成伙伴。 |

两版自带的 Gson 都缺少 [2.11.0 新增的 `Strictness.STRICT`](https://github.com/google/gson/releases/tag/gson-parent-2.11.0)。需确保模型计划和预算记录仍会拒绝非法 JSON，并逐版核验重映射后的 Mixin，实测误伤拦截、急停和开放局域网时的撤权。

## 0.2.0 历史验收

下方是 2026-12-27 的 [0.2.0 版本](https://github.com/tyuubfjkn/MineBot/tree/7300066607c481b51e01978145ed1d5703f5135a)数据。旧版界面、模组组合与性能记录仅适用于当时的包。

### 实测结果

| 游戏 | 单人生存 | 局域网切换 | 独立服 | 加入原版或同名指令服 | 自动回归 | 正版双客户端 |
| --- | --- | --- | --- | --- | --- | --- |
| 26.4 | 通过 | 有限制（模拟通过） | 通过（本机空服和游戏测试） | 通过（本机回环） | 通过 | 未测（待真人验收） |
| 26.4.1 | 通过 | 有限制（模拟通过） | 通过（本机空服和游戏测试） | 通过（本机回环） | 通过 | 未测（待真人验收） |
| 1.21.11 | 通过 | 有限制（模拟通过） | 通过（本机空服和游戏测试） | 通过（本机回环） | 通过 | 未测（待真人验收） |
| 26.3 | 通过 | 有限制（模拟通过） | 通过（本机空服和游戏测试） | 通过（本机回环） | 通过 | 未测（待真人验收） |
| 26.2 | 通过 | 有限制（模拟通过） | 通过（本机空服和游戏测试） | 通过（本机回环） | 通过 | 未测（待真人验收） |
| 26.1.2 | 通过 | 有限制（模拟通过） | 通过（本机空服和游戏测试） | 通过（本机回环） | 通过 | 未测（待真人验收） |

- **单人**　分别检查关闭和开启作弊、自然地形和超平坦、改名、存物重生、两档反复切换、同名冲突、跨维度、切换游戏模式、暂停撤权、双角色存取、采铁交货与搭桥。模型连接使用本机 HTTPS 模拟服务。普通聊天与固定口令不发模型请求，两个伙伴的一条任务只需一次推理。急停或切换模式后，迟到的回复不会继续执行。
- **局域网**　只在隔离实例里调用发布前保护逻辑和模拟已开放状态。核对角色、权限、旧面板和新指令，没有向局域网发布游戏世界。26.4 早期测试中，另一个语音模组曾自行开启 UDP 服务，已在隔离配置里关闭并复测，详见 [26.4 测试记录](client-26.4.md)。
- **独立服和访客**　正式 JAR 在启用认证和白名单的空服上启动、注册指令、保存并关闭。身份规则另用游戏测试覆盖。访客使用只对本机开放的空服与测试身份，分别测试未装 MineBot、其他同名命令、无绑定和协议模拟。协议模拟只代表面板协商和受限状态下发。未使用真实账号、线上服、玩家存档或付费服务。
- **画面**　实际检查了单客户端面板和头顶状态遮挡。外观数据用模拟来源检查选择、更新与重置。真实皮肤、装备和两名正版玩家同屏观察仍按[真人验收单](vanilla-clients.md)另测。

### 版本对应的发行包

表中提交对应进游戏验收的源码。六个版本都在 [3a97df3](https://github.com/tyuubfjkn/MineBot/commit/3a97df3) 重新构建，测试数量以这次构建为准。只有发行包的 SHA-256 与进游戏验收的包完全相同，才沿用该版的游戏记录。只分发 MineBot 自身，不分发游戏、映射或第三方模组。

| 游戏 | 测试日期（UTC） | 提交 | 字节数 | SHA-256 |
| --- | --- | --- | ---: | --- |
| 26.4 | 2026-12-27 | [3a97df3](https://github.com/tyuubfjkn/MineBot/commit/3a97df3) | 482,538 | `c98b993065e447210870fd9c9466e96b8ba756e0b898e0d942e746577181ccf4` |
| 26.4.1 | 2026-12-27 | [3a97df3](https://github.com/tyuubfjkn/MineBot/commit/3a97df3) | 482,538 | `37f16445debd0744ca227a109414aba76d5a9cc40abc35ea5ed533a98ad01ee3` |
| 1.21.11 | 2026-12-27 | [57846ac](https://github.com/tyuubfjkn/MineBot/commit/57846ac) | 486,161 | `26ffaa33a8b6a9c4845a7ab74ecb067a30b5ef1c52ec17ccc0b11ebe11f28e39` |
| 26.3 | 2026-12-27 | [57846ac](https://github.com/tyuubfjkn/MineBot/commit/57846ac) | 482,716 | `7550fe6bfe954654059bda8f6616b8677fd89d8fb861d04deb93922a580ee632` |
| 26.2 | 2026-12-27 | [57846ac](https://github.com/tyuubfjkn/MineBot/commit/57846ac) | 484,010 | `ca81aa2a0d7f28182a88e18d99bdbdf80e5036eee9ed9254dfcbba2203351426` |
| 26.1.2 | 2026-12-27 | [055ebcb](https://github.com/tyuubfjkn/MineBot/commit/055ebcb) | 483,946 | `632280a6cb5d70ca4252a25cec80f60d8ae5312196f62bda6e801b532d50b00d` |

### 回归与环境

Windows x64，Gradle 9.9.4，Fabric Loom 1.20.2。模组单元测试包含发行包校验。游戏测试一栏分别列出 MineBot 和原版用例。每行主批次验证客户端、服务端和来访连接共 22 场，合计 26 个进程，分别检查退出、保存、场景结果和测试目录清理。运行记录检查数是这些场景内的断言。每版另测了一次模型还没回复时切换模式的情况。

| 游戏 | 模组测试 | 管理工具测试 | 游戏测试 | 运行记录检查数 | 本机资源索引 |
| --- | ---: | ---: | ---: | ---: | --- |
| 26.4 | 317 | 37 | 30 + 1 | 689 | 36 |
| 26.4.1 | 317 | 37 | 30 + 1 | 686 | 36 |
| 1.21.11 | 349 | 37 | 30 + 1 | 682 | 29（目标 29，使用本机资源回退） |
| 26.3 | 317 | 37 | 30 + 1 | 686 | 36（目标 34，使用本机资源回退） |
| 26.2 | 319 | 37 | 30 + 1 | 686 | 36（目标 32，使用本机资源回退） |
| 26.1.2 | 319 | 37 | 30 + 1 | 685 | 36（目标 30，使用本机资源回退） |

资源索引有差异的目标包括 1.21.11（本机 29，目标 29）、26.3（本机 36，目标 34）、26.2（本机 36，目标 32）、26.1.2（本机 36，目标 30）。编号相同也可能文件摘要不同。这些目标使用已有资源完成界面和运行验证，没有为测试下载素材。不能据此断言所有语言、音效和贴图都与全新安装完全相同。

1.21.11 的早期测试客户端曾用虚构的测试身份自动尝试访问 Realms，收到 401 拒绝。此后只给临时 Java 进程指定本机域名表，未改动操作系统或玩家设置。最终验收中，无法访问 Realms 和官方公钥服务是预期现象，不能据此验证正版登录或 Realms 联机。

#### 回归中发现的问题

- **授权**　部分版本会在向局域网开放时批量授予管理权限。现在根据房主身份、明确授予的权限和当前连接分别复核。重复触发已开放世界的发布逻辑不会清空后来重新授权的任务。
- **输入法**　26.2 实测曾在切换焦点后，把密钥框里还没上屏的文字带到普通输入框。修复后分别检查普通框能显示预编辑文字、密钥框不显示、离开密钥框不会带出文字。此检查在支持相关输入法事件的 26.x 版本运行。
- **物品拾取**　26.2 有一次精准采集测试中，矿石已被挖走，断言时没有拾到对应物品。旧记录不足以还原当时的掉落路径。测试已把矿位移到场地内侧，增加诊断并要求伙伴先走近，再实际挖出和拾取物品。保留对背包内实际矿石数量的检查，连续三次完整游戏测试均通过。另一次访客测试中，本机计时中断约 16 分钟导致超时。原进程退出并清理后，同一成品从该场景重新测试通过。

### 常用模组组合

每个版本都测试基础依赖和常用组合。下列版本来自测试文件，玩家可自行决定是否安装这些性能或图形模组。没有测试光影包。26.4 还加入 Dynamic FPS、EntityCulling、FerriteCore、ImmediatelyFast 和 Simple Voice Chat。

| 游戏 | Sodium | Lithium | Iris |
| --- | --- | --- | --- |
| 26.4 | 0.9.4+mc26.4 | 0.27.1+mc26.4 | 1.12.5+mc26.4.1 |
| 26.4.1 | 0.9.4+mc26.4 | 0.27.1+mc26.4 | 1.12.5+mc26.4.1 |
| 1.21.11 | 0.8.14+mc1.21.11 | 0.21.4+mc1.21.11 | 1.10.8+mc1.21.11 |
| 26.3 | 0.9.3+mc26.3 | 0.26.6+mc26.3 | 1.12.3+mc26.3 |
| 26.2 | 0.9.2+mc26.2 | 0.25.3+mc26.2 | 1.11.4+mc26.2 |
| 26.1.2 | 0.9.2+mc26.1.2 | 0.24.7+mc26.1.2 | 1.11.4+mc26.1.2 |

### 性能抽样

每行都按 **仅依赖 / 装模组但无伙伴 / 单伙伴 / 双伙伴** 排列。时间单位为毫秒，两列变化值都以装模组但无伙伴为基线。首次位移一栏列出单伙伴和双伙伴中先动的一名。预热 200 刻，采样 600 刻，沿用 [26.4 路线和设置](client-26.4.md#性能抽样)。P95 表示 95% 的样本不超过该值。首次位移包含等待游戏刻的时间，末次堆用量是瞬时读数，受垃圾回收时机影响。

| 游戏 | 刻耗时 P95 | 双伙伴变化 | 帧时间 P95 | 双伙伴变化 | 首次位移 | 末次堆用量 MiB |
| --- | --- | ---: | --- | ---: | --- | --- |
| 26.4 | 1.415 / 1.267 / 1.570 / 1.735 | +0.468 | 18.272 / 18.217 / 18.207 / 18.236 | +0.10% | 79.5 / 89.7 | 443 / 483 / 606 / 468 |
| 26.4.1 | 1.306 / 1.379 / 1.660 / 1.618 | +0.239 | 18.257 / 18.304 / 18.314 / 18.235 | -0.38% | 101.4 / 99.4 | 537 / 589 / 476 / 577 |
| 1.21.11 | 1.375 / 1.370 / 1.701 / 1.643 | +0.273 | 18.252 / 18.183 / 18.230 / 18.220 | +0.20% | 98.8 / 101.5 | 378 / 381 / 495 / 395 |
| 26.3 | 1.181 / 1.217 / 1.433 / 1.534 | +0.317 | 18.114 / 18.113 / 18.097 / 18.097 | -0.09% | 72.6 / 107.7 | 470 / 568 / 461 / 420 |
| 26.2 | 1.342 / 1.396 / 1.442 / 1.456 | +0.060 | 18.218 / 19.564 / 19.350 / 19.628 | +0.33% | 66.0 / 60.8 | 319 / 390 / 341 / 494 |
| 26.1.2 | 1.221 / 1.272 / 1.378 / 1.380 | +0.108 | 19.404 / 19.474 / 19.524 / 19.470 | -0.02% | 73.4 / 63.1 | 380 / 375 / 306 / 343 |

26.4、26.4.1 和 1.21.11 在独立的 Windows 桌面上运行性能测试，避免测试窗口占用鼠标。其余三版使用原来的窗口环境。每一行的四组对照都在同一种环境下测得，适合看同一版本开关伙伴的差别，不适合给六个版本排快慢。

各行双伙伴增量均在计划的本机参考值内（游戏刻不超过 2 毫秒、帧时间不超过 10%）。采样用于发现明显回退，帧率上限会掩盖部分差别。不同硬件、光影、复杂寻路和网络条件下，实际用时会变。首次位移针对本地下达的固定口令，不含模型响应时间。
