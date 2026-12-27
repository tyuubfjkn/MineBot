# 在本机空白测试服安装 MineBot

自己玩或把单人世界开放到局域网，请看[房主指南](../testing/singleplayer.md)。下面的登记和配置步骤仅供独立服使用。先在[兼容表](../testing/fabric-versions.md)查明已验收的游戏版本、依赖和限制。同一游戏版本的单人房主、局域网房主和独立服共用一份 MineBot JAR。

**这是开发版。** 先用一个全新的 Fabric 专用服务端、一名正版玩家 A 和一名伙伴。第一次只试跟随和急停，不需要 API Key、管理工具或施工区。不要使用正式服、已有世界或单人游戏目录。

## 1. 准备文件

在普通用户终端运行 `java -version`，核对实际启动游戏的 Java 版本。26.x 用 Java 25，1.21.11 用 Java 21，无需预览参数。按目标选择启动器的 Minecraft 和 Loader 版本。对照[依赖锁文件](../../gradle/targets/)核对 Loader、Fabric API 和 Carpet，再按兼容表核对 MineBot 的完整文件名及 SHA-256。从源码构建时按[发布检查表](release-checklist.md)取该目标的 `libs/minebot.jar`。已有对应成品时直接校验。

**复制 MineBot 之前先留底。** 记录启动器和模组的文件名、版本、SHA-256 及配置。全新目录就记下尚未生成世界和配置。演练恢复时先只装基础依赖，按第 2 步启动新空服、安全停服，另存完整副本，再放入 MineBot。

下表以 [26.4 测试服](../../THIRD_PARTY_NOTICES.md)为例。将启动器保存为 `fabric-server-launch.jar`，方便按下面的命令启动。

| 文件 | 在哪里使用 |
| --- | --- |
| [Fabric 专用服务端启动器](https://fabricmc.net/use/server/) 2.0.1，选择 Minecraft Java 26.4、Loader 0.20.1 | 单独新建一个空目录，启动器放在这一层。下文称它为测试服目录 |
| [Fabric API 0.169.4+26.4](https://github.com/FabricMC/fabric-api/releases/tag/0.169.4%2B26.4)、[Carpet 26.4.1+v261219](https://github.com/gnembon/fabric-carpet/releases/tag/v26.4.1) | 在测试服目录新建 `mods`，每种只放一个对应版本的 JAR |
| `build/libs/minebot.jar` | 复制到 `mods/minebot.jar`。若已有同一成品 `minebot-0.2.0+mc26.4-fabric.jar`，直接放这一份即可。不要复制整个 `build`、测试模组或开发用的世界 |
| `admin/build/distributions/minebot-admin.zip` | 可选的 Linux 服主工具，单独用 Java 25 运行，留在测试服目录外。不要将它或其中的 JAR 放进 `mods` |

**每个实例只放一份匹配的 MineBot。** 更新前先正常停服或退出客户端，把旧包移出 `mods`，连同清单备份到实例外。替换后核对其他模组的摘要未变。依赖不匹配时先核对版本和文件，改名无法转版。换游戏版本另建空世界。要撤销世界变化，请按[回退步骤](rollback.md)在另一目录恢复同一游戏版本、同一时间点的完整副本。

玩家从同版 Java 客户端进入“多人游戏”。服务器允许时，已绑定的主人可用同版原版客户端发令，双端画面按[原版客户端检查表](../testing/vanilla-clients.md)另验。需使用面板时，客户端也要安装匹配的 Fabric、Fabric API、Carpet 和 MineBot。已绑定的主人可在支持面板的独立服按 `Esc` → MineBot 操作自己的伙伴。添加角色、施工区和模型额度仍由服主管理。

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

## 3. 登记一个伙伴

在测试服目录新建 `config/minebot`。把下面的文件保存为 UTF-8。不要修改项目源码中的样例。

- `bots.json` 用[完整的单角色配置](../testing/sessions.md#配置)，注册名保留 `MB-Scout`。把 `owner` 换成 A 的 UUID，`world` 填世界目录末级名称，这里为 `world`。用[首次上线说明](../testing/first-join.md)中的 PowerShell 命令为新角色生成一对独立的 `id`、`body`，填好营地坐标。以后重登不要重新生成。随包的 [bots.json](../../src/main/resources/examples/bots.json) 中 `bots` 为空，`exampleOnly` 里的 `MB-Fixture` 不会上线。
- `policy.json` 复制[默认配置](../../src/main/resources/examples/policy.json)。保持 `enableAI` 为 `false`，玩家、允许世界、施工区等名单均为空。暂时不建 `skins.json`，可使用默认外观。

## 4. 看它跟上来，再喊停

按第 2 步启动，A 进服后走到营地附近，留出伙伴站立的位置。在**游戏聊天框**逐行发送，保留英文花括号。

```text
/ai MB-Scout {status}
/ai MB-Scout {join}
/ai MB-Scout {status}
```

第一次应看到 `offline`。上线需要一点时间，若仍在加入就稍等，再查一次 `status`。看到 `online` 后输入 `/ai MB-Scout {follow}`，沿平地走几格。它跟来时输入 `/ai MB-Scout {stop}`，再走几格，确认不再跟随。测试结束输入 `/ai MB-Scout {leave}`，再查 `status` 确认离线。紧急时用 `/ai all {stop}` 停下你名下的所有伙伴。

| 遇到的情况 | 怎么检查 |
| --- | --- |
| 没有 `/ai`，或日志提示 `MineBot disabled` | 检查是否启动了正确的 Fabric 实例。停服后核对 `mods`、`bots.json` 的位置、JSON 格式及该世界的档案 |
| `Companions are unavailable. Check the server registration.` | 先等服务端载入完成。若一直不可用，停服后核对本实例的 `config/minebot/bots.json`，特别留意误加的 `.txt` 后缀。缺少该文件时仍有 `/ai`，日志中也可能没有 `MineBot disabled` |
| 不认识名字或拒绝指令 | 确认由 A 在游戏里发令，`owner` 对应 A，`bots` 数组里确有该伙伴。改名后要用新昵称 |
| 拒绝上线 | 靠近营地或上次离线位置让区块加载，移开占位者。若涉及身份冲突、旧档或保存失败，按[重登说明](../testing/rejoin.md)排查，保留原文件 |
| 能跟随，不能挖矿或搭桥 | 空施工区会拒绝改方块。需要时按[施工区说明](../testing/work-zone.md)只开放小块空地。同一世界所有已绑定伙伴共用范围，`allowedPlayers` 只限制模型请求 |

## 以后再试

[英文口令](../commands.md) · [改名和重登](../testing/first-join.md) · [采铁和交货](../testing/offline-trip.md) · [皮肤选择](../appearance.md) · [回退](rollback.md)

需要自然语言时再读[设置工具](setup.md)和[密钥说明](../api-key.md)。同一 Linux 系统上的实例可能共用 `/etc/minebot`。即使向导显示 `Configured, unverified`，一旦游戏策略放行也可能发送收费请求。练习向导时保持 `enableAI=false`，只用[普通用户临时目录](setup.md#无特权演练)、假输入和本机模拟端点，跳过联网测试。测试服不会自动切换到这个临时目录，联调前请按该节指定启动参数。
