# MineBot 0.2.0 · Fabric 版本和验收范围

[单机上手](singleplayer.md) · [指令表](../commands.md) · [独立服安装](../ops/install.md) · [26.4 实测细节](client-26.4.md)

## 我该选哪个包

在启动器里确认 **Minecraft Java 版的完整版本号**，选下表中对应的一行。每个实例只放一个 MineBot。文件名是 `minebot-0.2.0+mc<游戏版本>-fabric.jar`，例如 26.4 就用 `minebot-0.2.0+mc26.4-fabric.jar`。六个目标都用 **Fabric Loader 0.20.1**，在启动器里选择。Fabric API、Carpet 和 MineBot 放进该实例的 `mods` 目录。表内链接指向依赖发布位置。右侧锁文件列出完整版本、Carpet 文件名和校验值。

| Minecraft | 运行 Java | Fabric API | Carpet | 依赖锁 |
| --- | ---: | --- | --- | --- |
| 26.4 | 25 | [0.169.4+26.4](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.169.4%2B26.4/) | [26.4.1+v261219](https://github.com/gnembon/fabric-carpet/releases/tag/v26.4.1) | [26.4.properties](../../gradle/targets/26.4.properties) |
| 26.4.1 | 25 | [0.169.4+26.4.1](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.169.4%2B26.4.1/) | [26.4.1+v261219](https://github.com/gnembon/fabric-carpet/releases/tag/v26.4.1) | [26.4.1.properties](../../gradle/targets/26.4.1.properties) |
| 1.21.11 | 21 | [0.141.7+1.21.11](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.141.7%2B1.21.11/) | [1.4.194+v251223](https://github.com/gnembon/fabric-carpet/releases/tag/1.4.194) | [1.21.11.properties](../../gradle/targets/1.21.11.properties) |
| 26.3 | 25 | [0.170.0+26.3](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.170.0%2B26.3/) | [26.3+v260915](https://github.com/gnembon/fabric-carpet/releases/tag/v26.3) | [26.3.properties](../../gradle/targets/26.3.properties) |
| 26.2 | 25 | [0.161.2+26.2](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.161.2%2B26.2/) | [26.2+v260616](https://github.com/gnembon/fabric-carpet/releases/tag/v26.2) | [26.2.properties](../../gradle/targets/26.2.properties) |
| 26.1.2 | 25 | [0.155.5+26.1.2](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.155.5%2B26.1.2/) | [26.1+v260402](https://github.com/gnembon/fabric-carpet/releases/tag/v26.1) | [26.1.2.properties](../../gradle/targets/26.1.2.properties) |

单人世界和局域网房主在自己的客户端里装这三件即可。独立服使用与游戏版本对应的同一份 MineBot 包，另按服务器指南登记角色和主人。独立服中已绑定伙伴的玩家可用同版原版客户端发英文口令。局域网访客不能指挥伙伴。进入没有装 MineBot 的服务器时，自己的客户端无法让服务器多出一名伙伴。

**不要混用相邻版本。** 在运行 26.4 的本机空服中放入 26.4.1 包时，Fabric 在进入世界前指出版本冲突。升级时退出游戏、备份世界，把旧包移出 `mods` 再放入新包。若要退回，先移出新包、还原旧包。只换模组不会撤销世界里已经发生的挖掘、掉落或放置。不要用不同游戏版本轮流打开同一份原始存档。

## 实测结果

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

## 版本对应的发行包

表中提交对应进游戏验收的源码。六个版本都在 [3a97df3](https://github.com/tyuubfjkn/MineBot/commit/3a97df3) 重新构建，测试数量以这次构建为准。只有发行包的 SHA-256 与进游戏验收的包完全相同，才沿用该版的游戏记录。只分发 MineBot 自身，不分发游戏、映射或第三方模组。

| 游戏 | 测试日期（UTC） | 提交 | 字节数 | SHA-256 |
| --- | --- | --- | ---: | --- |
| 26.4 | 2026-12-27 | [3a97df3](https://github.com/tyuubfjkn/MineBot/commit/3a97df3) | 482,538 | `c98b993065e447210870fd9c9466e96b8ba756e0b898e0d942e746577181ccf4` |
| 26.4.1 | 2026-12-27 | [3a97df3](https://github.com/tyuubfjkn/MineBot/commit/3a97df3) | 482,538 | `37f16445debd0744ca227a109414aba76d5a9cc40abc35ea5ed533a98ad01ee3` |
| 1.21.11 | 2026-12-27 | [57846ac](https://github.com/tyuubfjkn/MineBot/commit/57846ac) | 486,161 | `26ffaa33a8b6a9c4845a7ab74ecb067a30b5ef1c52ec17ccc0b11ebe11f28e39` |
| 26.3 | 2026-12-27 | [57846ac](https://github.com/tyuubfjkn/MineBot/commit/57846ac) | 482,716 | `7550fe6bfe954654059bda8f6616b8677fd89d8fb861d04deb93922a580ee632` |
| 26.2 | 2026-12-27 | [57846ac](https://github.com/tyuubfjkn/MineBot/commit/57846ac) | 484,010 | `ca81aa2a0d7f28182a88e18d99bdbdf80e5036eee9ed9254dfcbba2203351426` |
| 26.1.2 | 2026-12-27 | [055ebcb](https://github.com/tyuubfjkn/MineBot/commit/055ebcb) | 483,946 | `632280a6cb5d70ca4252a25cec80f60d8ae5312196f62bda6e801b532d50b00d` |

## 回归与环境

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

### 回归中发现的问题

- **授权**　部分版本会在向局域网开放时批量授予管理权限。现在根据房主身份、明确授予的权限和当前连接分别复核。重复触发已开放世界的发布逻辑不会清空后来重新授权的任务。
- **输入法**　26.2 实测曾在切换焦点后，把密钥框里还没上屏的文字带到普通输入框。修复后分别检查普通框能显示预编辑文字、密钥框不显示、离开密钥框不会带出文字。此检查在支持相关输入法事件的 26.x 版本运行。
- **物品拾取**　26.2 有一次精准采集测试中，矿石已被挖走，断言时没有拾到对应物品。旧记录不足以还原当时的掉落路径。测试已把矿位移到场地内侧，增加诊断并要求伙伴先走近，再实际挖出和拾取物品。保留对背包内实际矿石数量的检查，连续三次完整游戏测试均通过。另一次访客测试中，本机计时中断约 16 分钟导致超时。原进程退出并清理后，同一成品从该场景重新测试通过。

## 常用模组组合

每个版本都测试基础依赖和常用组合。下列版本来自测试文件，玩家可自行决定是否安装这些性能或图形模组。没有测试光影包。26.4 还加入 Dynamic FPS、EntityCulling、FerriteCore、ImmediatelyFast 和 Simple Voice Chat。

| 游戏 | Sodium | Lithium | Iris |
| --- | --- | --- | --- |
| 26.4 | 0.9.4+mc26.4 | 0.27.1+mc26.4 | 1.12.5+mc26.4.1 |
| 26.4.1 | 0.9.4+mc26.4 | 0.27.1+mc26.4 | 1.12.5+mc26.4.1 |
| 1.21.11 | 0.8.14+mc1.21.11 | 0.21.4+mc1.21.11 | 1.10.8+mc1.21.11 |
| 26.3 | 0.9.3+mc26.3 | 0.26.6+mc26.3 | 1.12.3+mc26.3 |
| 26.2 | 0.9.2+mc26.2 | 0.25.3+mc26.2 | 1.11.4+mc26.2 |
| 26.1.2 | 0.9.2+mc26.1.2 | 0.24.7+mc26.1.2 | 1.11.4+mc26.1.2 |

## 性能抽样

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

## 从源码构建

默认使用 26.4。构建、单元测试和验包需要 JDK 25。运行 1.21.11 的游戏测试还要让 Gradle 找到 JDK 21，可用 `.\gradlew.bat -q javaToolchains` 查看。游戏本身使用表内的 Java 版本，无需启用预览特性。在 Windows PowerShell 中可运行下列命令。

```powershell
.\gradlew.bat clean build :admin:test clientProbeJar runGameTest verifyDistribution --rerun-tasks
.\gradlew.bat "-Ptarget=1.21.11" clean build :admin:test clientProbeJar runGameTest verifyDistribution --rerun-tasks
```

其他版本把第二行的版本号换为目标即可。Linux 和 macOS 使用 `./gradlew`。26.4 的成品是 `build/libs/minebot.jar`，其他目标为 `targets/<版本>/build/libs/minebot.jar`。文件名相同，安装前请核对构建时的游戏版本和校验值。1.21.11 的发行包已经重映射到 Fabric 的 intermediary 命名空间。开发产物、测试用探针和管理工具都不能放进游戏的 `mods` 目录。

构建命令不会替你完成表中的全部客户端体验测试。请另按[发布检查表](../ops/release-checklist.md)用隔离实例验收发行包，并核对本次输出的摘要。

## 仅评估的更早版本

以下两版仅做移植评估，**目前均不支持**。尚未完成 MineBot 构建和游戏验收，没有可安装的发行包。

| 游戏 | 运行环境和可查的依赖 | 继续移植前需要解决的事 |
| --- | --- | --- |
| 1.21.1 | [Java 21、Gson 2.10.1](https://piston-meta.mojang.com/v1/packages/467f556e32880aa59b8eb2d209e83d96202cf94a/1.21.1.json) · [Fabric API 0.116.19+1.21.1](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.116.19+1.21.1/) · [Carpet 1.4.147](https://github.com/gnembon/fabric-carpet/releases/tag/1.4.147) | 可先评估复用 1.21.11 的 Java 21 构建流程。[Carpet 的 `respawnFake`](https://github.com/gnembon/fabric-carpet/blob/1.4.147/src/main/java/carpet/patches/EntityPlayerMPFake.java#L115) 接收四个参数。仍须核验重生前后的 UUID 绑定，以及 [`writeCompressed` 写入 `Path`](https://maven.fabricmc.net/docs/yarn-1.21.1+build.3/net/minecraft/nbt/NbtIo.html) 前能否准确识别存档错误。 |
| 1.20.1 | [Java 17、Gson 2.10](https://piston-meta.mojang.com/v1/packages/7d22ec1fc932b4fcd0606ad7d076e47c31bb98c9/1.20.1.json) · [Fabric API 0.92.13+1.20.1](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.92.13+1.20.1/) · [Carpet 1.4.112](https://github.com/gnembon/fabric-carpet/releases/tag/1.4.112) | 若保留 Java 17，需替换 `List.getFirst()` 等新版接口。[假人重生只接收三个参数](https://github.com/gnembon/fabric-carpet/blob/1.4.112/src/main/java/carpet/patches/EntityPlayerMPFake.java#L102)，[`writeCompressed` 使用 `File`](https://maven.fabricmc.net/docs/yarn-1.20.1+build.10/net/minecraft/nbt/NbtIo.html)。需改写重生和存档挂钩，验证死亡后物品不会重复、存档失败时不会再次生成伙伴。 |

两版自带的 Gson 都缺少 [2.11.0 新增的 `Strictness.STRICT`](https://github.com/google/gson/releases/tag/gson-parent-2.11.0)。需确保模型计划和预算记录仍会拒绝非法 JSON，并逐版核验重映射后的 Mixin，实测误伤拦截、急停和开放局域网时的撤权。
