# 第一次让伙伴上线

这一页供独立服玩家使用。自己玩请按[单人生存指南](singleplayer.md)在客户端安装对应版本，无需另开服务器。

在本机单独启动 Fabric 专用服务端，用一个新的空世界，确认它加载了[指定的依赖与 MineBot](fabric-versions.md#我该选哪个包)。客户端用 Java 版的“多人游戏”连接这台测试服。下面的 `/minebot` 指令都在绑定玩家自己的聊天框里输入，不需要 API Key。

**自己试跟随时只需要一名绑定玩家 A。** 用没有 OP 权限的正版账号进入。测试伙伴由服务器创建，不需要给它提供密码或另一个登录账号。等到检查旁观者权限或[双端画面](vanilla-clients.md)时，再请另一名无 OP 的玩家 B 加入。

在测试服启动前打开正版验证和白名单。服主在**服务端控制台**输入 `whitelist add 玩家名`，把“玩家名”换成 A 的正版名字。需要 B 时再单独添加 B。用 `whitelist list` 确认名单。**只加真人。** 不要把伙伴的登记名、昵称或 `body` 加入白名单或 OP 名单，身份冲突会让它无法上线。A 先进入测试服找好安全营地，记下位置后退出。服主在控制台输入 `stop`，等世界保存并关服。

## 准备一个角色

0.4.0 可由服主先登记伙伴，也可按[创建权限与人数上限](../ops/install.md)开放自助创建。每位主人默认登记 1 位，离线也占名额。以下演示预先登记的做法。

开发包里的 [bots.json 样例](../../src/main/resources/examples/bots.json)默认没有启用任何伙伴。`exampleOnly` 只用来展示字段。第一次请复制下面第 1 步链接中的整段示例，确认 `bots` 的方括号里有一个角色。

1. 关服后打开测试服目录里的 `whitelist.json`，找到 `name` 为 A 游戏名的那一条。按[角色配置示例](sessions.md)准备 `config/minebot/bots.json`，把那一条的 `uuid` 原样复制到 `owner`，并将 `world` 改成测试世界的目录名。不要把任何人的登录令牌、密码或私钥写入配置。
2. 为新角色生成独立的 `id` 和 `body`。在 Windows PowerShell 里运行下面的三行会显示一对新值。把输出抄到该角色对应的两个字段，每个新角色只生成一次。已有角色重登时保持这两个字段不变。

   ```powershell
   $id = [guid]::NewGuid().ToString("D")
   $body = $id.Remove(14, 1).Insert(14, "8")
   [pscustomobject]@{ id = $id; body = $body }
   ```

3. 示例注册名为 `MB-Scout`。把营地坐标改成主世界中已加载、可站立又无人占用的位置。比如地面那块石头在 Y=70，脚下的空气格就填 Y=71。测试服启动后，A 走到营地附近，留出角色脚下和头顶两格空间。

## 在游戏里输入

逐条执行，每条只输入一行。先选分组，再输入操作和伙伴名。用 `/minebot help` 查看入口。第一行把称呼改成 MineBot。也可以换成自己喜欢的名字，后面每一行都用新名字，配置文件中的注册名和两个身份编号保持原样。刚发出上线请求时可能显示正在加入，等伙伴出现后再查状态。

```text
/minebot bot rename MB-Scout MineBot
/minebot bot join MineBot
/minebot bot status MineBot
```

确认状态是 `online` 后，在开阔平地上试试[跟随](../survival-status.md#主人死亡与跟随)。先走出几格，等它靠近，再让它原地等候。跑回去时它会留在原地。想让它只走回来一次，用 `return`。测试结束再下线。

```text
/minebot command follow MineBot
/minebot command wait MineBot
/minebot command return MineBot
/minebot bot leave MineBot
```

改名后只有新称呼生效。上面示例中的 `MB-Scout` 是内部注册名，`MineBot` 是可以编辑的昵称。它们指向同一个角色，改名不会换背包。重启后，如果想恢复原称呼，可以输入下面两行。

```text
/minebot bot resetname MineBot
/minebot bot join MB-Scout
```

昵称可以用中文，例如 `/minebot bot rename MB-Scout 星河`，下次输入 `/minebot bot status 星河`。动作关键字使用英文。昵称要能唯一指向这位伙伴，避开已有角色和其他玩家的名字，不使用保留字 `all`、空格、逗号或花括号。

等上下线和移动都试过，再根据[施工区配置](work-zone.md)准备矿场。只想让伙伴跟着走，可以保持默认的空施工区。

## 如何判断结果

| 观察 | 接下来怎么做 |
| --- | --- |
| 收到 `MineBot is offline` | 已认出这个角色。用 `/minebot bot join MineBot` 请求上线 |
| 上线失败 | 第一次上线时到营地附近。正常下线后重登时，到伙伴上次下线的位置附近。等区块加载、让开站位，再发 `join`。仍失败就检查绑定、当前世界和[离线记录](rejoin.md)，保留存档 |
| 名字不可用 | 确认用的是当前昵称、自己的角色和正确的标点。试另一个不冲突的名字 |
| B 输入 `/minebot bot leave MineBot` | 不应让 A 的伙伴下线。A 的 `status` 结果只有 A 收到 |
| 两个玩家看到的身体或文字不同 | 分开记录各自视角，参见[双客户端验收单](vanilla-clients.md) |

## T05 的实测范围

本节保留早期版本的实测结果和当时的指令。当前验收见 [0.4.0 生存验收](survival-0.4.md)。

独立空世界中，两个服务端测试连接通过游戏内指令分发器执行口令。已核对首次改名、旧名失效、中文昵称、冲突拒绝、私密查询、上下线、重启后保留昵称和重置。未加花括号、越权、混入未知名字、控制台或旁观者替换指令实体都没有改变伙伴。测试只检查服务端状态和数据包，真人登录与画面检查单列。
