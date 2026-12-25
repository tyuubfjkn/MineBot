# P0  独立服务端启动实测

每一组使用独立的新世界，先在基础环境和加装兼容模组的环境各启动一次，再用相同条件加载 MineBot。这里只验证服务端能启动、识别模组、响应命令、保存和退出。两名玩家实际看见角色以及生存状态恢复另行验收。

## 环境

测试机使用 Windows x64、Temurin 25.0.5.1+2、Minecraft Java 26.4、[Fabric 服务端启动器](https://fabricmc.net/use/server/) 2.0.1、Loader 0.20.1、[Fabric API](https://github.com/FabricMC/fabric-api/releases/tag/0.169.4%2B26.4) 0.169.4+26.4 和 [Carpet](https://github.com/gnembon/fabric-carpet/releases/tag/v26.4.1) 26.4.1+v261219。扩展组合加入 [Lithium](https://modrinth.com/mod/lithium/version/8yeb3Imo) 0.27.1 和 [Essential Commands](https://modrinth.com/mod/essential-commands/version/PGq3pHyP) 0.43.0。后两项只用于兼容性测试。

| 公开下载文件 | SHA-256 |
| --- | --- |
| 原版服务端 | `1b7108022d738aa558ae4834cc361f9fc0082f63b9d4962f21b191866e62465d` |
| Fabric 服务端启动器 | `0abccb63b8da78d517ab06010790988e6d95f5a2b1f22fbca6c91fd2337f09ab` |
| Fabric API | `789eaeb483dc47eb26946550e3df675c44051d92f7c5d1658a585e9c5fcc29a7` |
| Carpet | `52e418c67dbc2170f9775cb9ca1a2570177f45876b3e53a54485f26fdcdadfbc` |
| Lithium | `bacc39d892276ee41d9936f1eb6b192a7c47bb430ff35eefa1cc6b05d270e927` |
| Essential Commands | `9a302e02ee227007316fef47301391ca37977be8d8cfce46240535020c841329` |

## 如何复测

1. 每组使用全新目录。阅读并同意 [Minecraft EULA](https://www.minecraft.net/eula) 后再启动测试服。在 `mods/` 放入该组所列的模组，使用独立的白名单和 OP 列表，两份列表初始都为空。
2. 让服务端只监听本机，绑定 `server-ip=127.0.0.1` 和未占用的本机端口。设置 `online-mode=true`、`white-list=true`、`enforce-whitelist=true`、`gamemode=survival`。禁用 RCON 和查询。测试使用固定种子 261225、视距和模拟距离均为 3。
3. 用 Java 25 启动 Fabric 服务端，参数为 `-XX:ActiveProcessorCount=4 -Xms512M -Xmx2304M` 和 `nogui`。确认加载列表与预期一致，日志中的监听地址为回环地址。
4. 看到 `Done` 后执行控制台命令 `list` 和 `whitelist list`。扩展组用 `help tpa` 检查注册结果。最后运行 `save-all flush`、`stop`，核对保存消息、退出码和日志错误。

## 实测记录

| 组别 | 加载 MineBot | 自助传送 | Done 报告时间 | 保存并退出 |
| --- | --- | --- | --- | --- |
| A · 基础对照 | 否 | 未安装 | 1.698 s | 正常 |
| B · 加性能与传送模组 | 否 | 已注册 | 1.515 s | 正常 |
| C · 基础组合加 MineBot | 是 | 未安装 | 1.573 s | 正常 |
| D · 全部组合 | 是 | 已注册 | 1.599 s | 正常 |

四个进程都只绑定本机，保存后退出码为 0，无 ERROR 或 FATAL。C、D 两组的加载列表均含 `minebot 0.1.0`，两份 JAR 与 T01 的构建产物逐字节相同。该次构建的 SHA-256 为 `efc888bfdbd74d61a7912437950d30ee26d53b9725ecfc2d667f0e5a833ef8bd`。这是入口探针阶段的历史记录，玩家指令在后续阶段加入。

上述时间来自每组一次启动的 `Done` 行，不含下载和 JVM 初始化，不能用来推断性能提升。四组均出现 JOML 1.10.9 调用 `sun.misc.Unsafe` 的 Java 弃用警告。没有在线玩家，也没有调用语言模型。

## Linux 启动复核

在 WSL 的 Ubuntu 环境中用普通用户启动 D 组的独立空世界，使用 Java 25、512 MiB 初始堆、2 GiB 最大堆，核对 50 个依赖文件和四个外部模组。T07 阶段 MineBot 的 SHA-256 为 `1173c8c08390de8ba52ef6e76efeaa94cbffd0837801c38aa85e21c7473f0445`。仅监听 IPv4 回环地址，启用白名单，控制台确认 `ai` 和 `tpa` 已注册。测试服正常保存退出，临时目录已回收。这一轮只验证 Linux 启动和退出，未接入玩家。
