# 在本机空白测试服安装 MineBot 0.5.0

[v0.5.0-rc.1 预发布](https://github.com/tyuubfjkn/MineBot/releases/tag/v0.5.0-rc.1) 提供六个游戏版本各自的 JAR 和 `SHA256SUMS.txt`。按[版本表](../testing/fabric-versions.md#我该选哪个包)选一份，先核对文件名和完整摘要。自行构建请用[发布检查表](release-checklist.md)。0.2.0 仍为稳定版，旧版校验值只适用于对应旧包。

独立服从一个全新的 Fabric 测试目录、一名正版玩家 A 和一名伙伴开始。首次只试跟随和急停，无需密钥、管理工具或施工区。勿连接正式服或打开在玩的存档。单人或局域网请看[房主指南](../testing/singleplayer.md)。三种环境使用同一游戏版本对应的 JAR，只有原房主能在单人和局域网中指挥伙伴。

## 1. 准备文件

在普通用户终端运行 `java -version`，核对实际启动游戏的 Java。六个目标都用 **Fabric Loader 0.20.1**。下表列出[构建锁文件](../../gradle/targets/)中的版本，实际验收范围另见[兼容表](../testing/fabric-versions.md)。

| Minecraft Java 版 | 游戏 Java | Fabric API | Carpet |
| --- | --- | --- | --- |
| 26.4 | 25 | `0.169.4+26.4` | `26.4.1+v261219` |
| 26.4.1 | 25 | `0.169.4+26.4.1` | `26.4.1+v261219` |
| 26.3 | 25 | `0.170.0+26.3` | `26.3+v260915` |
| 26.2 | 25 | `0.161.2+26.2` | `26.2+v260616` |
| 26.1.2 | 25 | `0.155.5+26.1.2` | `26.1+v260402` |
| 1.21.11 | 21 | `0.141.7+1.21.11` | `1.4.194+v251223` |

1. 在空目录放入匹配游戏和 Loader 的 [Fabric 专用服务端启动器](https://fabricmc.net/use/server/)，命名为 `fabric-server-launch.jar`。下文称它为测试服目录。在 `mods` 中各放一份对应的 [Fabric API 和 Carpet](../../THIRD_PARTY_NOTICES.md)。按锁文件核对版本和摘要。
2. **安装 MineBot 前先留底。** 记录启动器、模组、配置、版本和 SHA-256。全新目录记下尚未生成世界和配置。要演练恢复，先按第 2 节只带基础依赖开服、正常停服，另存完整副本。
3. 使用预发布包时直接取匹配的 JAR。若从源码构建，26.4 取 `build/libs/minebot.jar`，其他版本取 `targets/<游戏版本>/build/libs/minebot.jar`。复制到 `mods` 时可按 `minebot-0.5.0+mc<游戏版本>-fabric.jar` 命名，例如 `minebot-0.5.0+mc26.4-fabric.jar`，核对复制前后 SHA-256 一致。不要复制开发包、探针、测试世界或 Linux 服主工具 `minebot-admin.zip`。

**每个实例只放一份匹配的 MineBot。** 更新前先正常停服或退出客户端，将旧包连同清单备份到实例外。替换后核对其他模组的摘要未变。改名无法转版，26.4 和 26.4.1 也需分别选包。换游戏版本另建空世界。升级演练仅用专门生成的 0.4.0 测试副本，先看[迁移和回退](rollback.md)。

玩家从同版 Java 客户端进入“多人游戏”。服务器允许时可用同版原版客户端发令，画面按[原版客户端检查表](../testing/vanilla-clients.md)另验。需用 Esc 面板时，客户端也要安装匹配的 Fabric、Fabric API、Carpet 和 MineBot，服务端须支持该功能。只给客户端装模组无法在外部服务器生成伙伴。

## 2. 只允许本机的白名单玩家进入

第一次开服前，在启动器旁新建纯文本 `server.properties`。确认文件没有多出的 `.txt` 后缀。下面用 `25565` 作为游戏端口示例，如已占用，选一个空闲端口，连接时也改成同一个数。

```properties
server-ip=127.0.0.1
server-port=25565
online-mode=true
white-list=true
enforce-whitelist=true
enable-rcon=false
enable-query=false
gamemode=survival
level-name=world
```

在**测试服目录**打开终端，运行下方命令。首次可能需要下载游戏和运行库。只在亲自阅读并同意 [Minecraft EULA](https://www.minecraft.net/eula) 后，才按启动器提示在本目录的 `eula.txt` 中确认并重新启动。保持正版验证和白名单，任何人都不授予 OP。

```sh
java -jar fabric-server-launch.jar nogui
```

等到 `Done`，核对日志中的监听地址为 `127.0.0.1`。地址、依赖或世界不对就先在**服务端控制台**输入 `stop`，等进程退出后检查目录和版本。

- **可选的安装前备份。** 如果在演练恢复，首次只加载基础依赖。核对列表有 `fabric-api` 和 `carpet`，没有 `minebot`。输入 `save-all flush`、`stop`，等服务完全退出后把整个测试服目录另存为“安装前”。再把 MineBot 放进 `mods`，用相同命令启动。
- **安装后。** 核对列表含 `fabric-api`、`carpet` 和 `minebot`，再继续下面三步。尚未登记伙伴时，查询指令可能显示伙伴不可用。

1. 在服务端控制台输入 `whitelist add 玩家名`，把“玩家名”换成 A 的正版名字，再输入 `whitelist list` 检查。需要旁观者 B 时才单独加 B。**只加真人**，不要把 `MB-Scout`、昵称或角色 UUID 加入白名单或 OP 名单。
2. A 在本机连接 `127.0.0.1:25565`，在主世界找一块安全平地。记录无人占用、脚下有实心地面、上方留有两格空气的位置。地面方块在 Y=70 时，营地 Y 填 71。A 离开营地几格再退出游戏。
3. 控制台依次输入 `save-all flush`、`stop`。等保存完成、进程退出，再从本目录 `whitelist.json` 找到 A 的 `uuid`。将这份已加载 MineBot、还没登记伙伴的世界、配置和模组清单单独保存为“已安装，未登记”，供[回退演练](rollback.md)对照。保留第 1 步的原始清单和副本。

## 3. 允许 A 创建伙伴

停服后在测试服目录新建 `config/minebot`。把下面内容保存为 UTF-8 的 `bots.json`，将示例 UUID 换成 A 在 `whitelist.json` 中的 UUID。把[默认策略](../../src/main/resources/examples/policy.json)另存为同目录的 `policy.json`，保留 `enableAI=false` 和空的施工区。`skins.json` 可以暂缺。

```json
{
  "bots": [],
  "creators": ["11111111-1111-4111-8111-111111111111"],
  "limitAdministrators": []
}
```

| `bots.json` 顶层字段 | 作用 |
| --- | --- |
| `bots` | 必须是数组。自助创建模式留空。也可用下方的静态绑定 |
| `creators` | 明确列出可自助创建的玩家 UUID。省略时已有静态绑定的主人可创建，空数组则无人可自助创建。移出名单不撤销已有伙伴的指挥权 |
| `limitAdministrators` | 可查看和调整其他玩家名额的 UUID。省略或空数组表示不额外授权。这里的授权不包括指挥、创建或模型使用权 |

两个权限数组各自使用完整、不重复的非零玩家 UUID。修改配置先停服，再重启加载。**不要把游戏生成的伙伴抄回 `bots.json`。** 独立服按世界把登记、每位主人的顺序和名额覆盖写入 `world/minebot/membership.json`。这里的 `world` 换成实际的世界目录名。

**可选的固定营地。** 要预先绑定 `MB-Scout`，可把本文示例的空数组替换为[静态配置示例](../testing/sessions.md#配置)里的 `bots` 数组。将 `world` 填为世界目录末级名称，`owner` 填 A 的 UUID，`camp` 填上一步的维度及脚下空气格。每个新伙伴生成独立的随机 UUID v4 作为 `id`，将第三组首位换成 `8` 得到 `body`。重登时两者都保持原值。随包[示例](../../src/main/resources/examples/bots.json)里的 `exampleOnly` 不参与登记。静态绑定占用同一套名额，下面的 `create MB-Scout` 要改成 `join MB-Scout`。

## 4. 看它跟上来，再喊停

按第 2 节重启，A 在安全平地留出站位。**在游戏聊天框逐条输入，先写分组，再写操作和名字。** 独立服的 `join` 只查已有登记，首次自助创建用 `bot create`。需要帮助用 `/minebot help bot`。

```text
/minebot bot status
/minebot bot create MB-Scout
/minebot bot status MB-Scout
```

等登记保存并上线。自助创建时首次在主人附近寻找安全落脚点。若已登记但未上线，检查位置后用 `/minebot bot join MB-Scout` 重试。确认在线后，主人在生存模式下输入 `/minebot command follow MB-Scout`，沿平地走几格。它跟来时输入 `/minebot command stop MB-Scout`，再走几格，确认不再跟随。最后用 `/minebot bot leave MB-Scout` 保存下线，输入 `/minebot bot status` 检查。

紧急时用 **`/minebot stop all`** 停止自己所有伙伴的任务。普通死亡仍会尝试复活，等待复活时用 `/minebot bot leave all` 可取消自动上线。极限死亡不会复活。更多操作见[指令速查](../commands.md)。主人死亡时存活伙伴留在原地，同一连接重生且权限有效时无需重新召唤。普通旁观模式仍可指挥，离开生存会停止跟随。真正断线、撤权或极限模式转旁观时，伙伴会保存下线。

## 5. 管理名额

每个世界按玩家 UUID 计数，各维度共用，默认 1 位。在**服务端控制台**直接输入下列命令，把 Alex 换成 A 的唯一玩家名或服务器已知的玩家 UUID。每次调额后等待保存结果，再查询或创建。游戏内有玩家管理权限（`ADMINS` 或更高）或列在 `limitAdministrators` 的玩家在命令前加 `/`。普通玩家用 `/minebot bot status` 查本人。

| 控制台命令 | 效果 |
| --- | --- |
| `minebot admin limit Alex` | 查登记数、上限、超额冻结数和剩余名额 |
| `minebot admin limit Alex 2` | 允许登记至 2 位。有创建权限且还有空位时，A 可用 `/minebot bot create Nova` |
| `minebot admin limit Alex 0` | 冻结全部伙伴，禁止新增和自动上线，保留数据 |
| `minebot admin limit Alex reset` | 清除覆盖，回到默认 1 位 |

上限为 0–255 的整数。降额时优先保留最早登记的伙伴，超额者停工下线。离线、冻结、等待复活和极限死亡均占名额。调高后由主人用 `join` 叫回可用者，旧任务不会自动继续。控制台的 `minebot` 指令只能管理名额。调额不会增加服务端容量或模型预算。

## 排查

| 遇到的情况 | 怎么检查 |
| --- | --- |
| 没有 `/minebot` 或日志提示 `MineBot disabled` | 核对实例、依赖、JSON 格式和世界档案。缺少 `bots.json` 时仍可能有指令且日志没有此报错 |
| `Companions unavailable. Check the world registration.` | 等待载入。若持续出现，停服检查 `config/minebot/bots.json` 的位置、文件后缀、必填的 `bots` 数组和世界记录 |
| 拒绝创建或找不到伙伴 | 核对正版验证、白名单、封禁、UUID、创建权限和名额。改名后按当前昵称发令 |
| `Limit not saved` | 原上限仍有效。查存储空间、目录写权限和文件占用，保留异常文件供排查。管理员用 `minebot admin limit Alex` 确认名额。降额时已下线的伙伴，由主人用 `/minebot bot join Nova` 按当前昵称手动召回 |
| 拒绝上线 | 靠近营地或上次离线位置加载区块，移开占位者。若身份冲突、存档异常或保存失败，按[回退步骤](rollback.md)保留现场 |
| 可以跟随，无法施工 | 用 `/minebot config work status` 检查脚下位置。按[施工区说明](../testing/work-zone.md)由服主配置小块空地。空施工区拒绝改方块，独立服中主人和伙伴都须为非 OP。冒险伙伴还需要能用于该方块的工具或材料 |

需要 `/minebot talk` 时再读[设置工具](setup.md)和[模型费用](../api-key.md)。同一 Linux 系统上的实例可能共用 `/etc/minebot`。即使显示 `Configured, unverified`，策略放行后也可能产生费用。练习向导时保持 `enableAI=false`，只用[普通用户临时目录](setup.md#无特权演练)和假输入，跳过联网测试。
