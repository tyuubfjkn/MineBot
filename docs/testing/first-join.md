# 第一次让伙伴上线

先准备全新的本机测试世界和两名无 OP 的测试者。A 是绑定玩家，B 是旁观者。保持正版验证和白名单，确认服务端加载了[固定版本的依赖和 MineBot](baseline.md)。下面的口令不需要 API Key。

## 准备一个角色

1. 停掉隔离测试服。按[角色配置示例](sessions.md)准备 `config/minebot/bots.json`。将 `world` 改成测试世界的目录名，`owner` 填 A 在这台测试服白名单里的正版 UUID。不要把任何人的登录令牌、密码或私钥写入配置。
2. 为新角色生成独立的 `id` 和 `body`。在 Windows PowerShell 里运行下面的三行会显示一对新值。把输出抄到该角色对应的两个字段，每个新角色只生成一次。已有角色重登时保持这两个字段不变。

   ```powershell
   $id = [guid]::NewGuid().ToString("D")
   $body = $id.Remove(14, 1).Insert(14, "8")
   [pscustomobject]@{ id = $id; body = $body }
   ```

3. 示例注册名为 `MB-Scout`。把营地坐标改成主世界中已加载、可站立又无人占用的位置。测试服启动后，A 走到营地附近，留出角色脚下和头顶两格空间。

## 在游戏里输入

逐条执行，每条只输入一行。花括号要保留。刚发出上线请求时可能显示正在加入，等伙伴出现后再查状态。

```text
/ai MB-Scout {rename MineBot}
/ai MineBot {join}
/ai MineBot {status}
```

确认状态是 `online` 后，在开阔平地上试试[跟随](navigation.md)。先走出几格，等它靠近，再让它原地等候。跑回去时它会留在原地。想让它只走回来一次，用 `return`。测试结束再下线。

```text
/ai MineBot {follow}
/ai MineBot {wait}
/ai MineBot {return}
/ai MineBot {leave}
```

改名后只有新称呼生效。上面示例中的 `MB-Scout` 是内部注册名，`MineBot` 是可以编辑的昵称。它们指向同一个角色，改名不会换背包。重启后，如果想恢复原称呼，可以输入下面两行。

```text
/ai MineBot {resetname}
/ai MB-Scout {join}
```

昵称可以用中文，例如 `/ai MB-Scout {rename 星河}`，下次输入 `/ai 星河 {status}`。动作关键字使用英文。昵称不能与其他角色或已知玩家冲突，不使用保留字 `all`、空格、逗号或花括号。

等上下线和移动都试过，再根据[施工区配置](work-zone.md)准备矿场。只想让伙伴跟着走，可以保持默认的空施工区。

## 如何判断结果

| 观察 | 接下来怎么做 |
| --- | --- |
| 收到 `MineBot is offline.` | 已认出这个角色。用 `/ai MineBot {join}` 请求上线 |
| 上线失败 | 先检查玩家是否站在营地上，再检查绑定、当前世界和[离线记录](rejoin.md)。不要删除存档绕过保护 |
| 名字不可用 | 确认用的是当前昵称、自己的角色和正确的大小写与标点。试另一个不冲突的名字 |
| B 输入 `/ai MineBot {leave}` | 不应让 A 的伙伴下线。A 的 `status` 结果只有 A 收到 |
| 两个玩家看到的身体或文字不同 | 分开记录各自视角，参见[双客户端验收单](vanilla-clients.md) |

## T05 的实测范围

独立空世界中，两个服务端测试连接通过游戏内指令分发器执行口令。已核对首次改名、旧名失效、中文昵称、冲突拒绝、私密查询、上下线、重启后保留昵称和重置。未加花括号、越权、混入未知名字、控制台或旁观者替换指令实体都没有改变伙伴。测试只检查服务端状态和数据包，真人登录与画面检查单列。
