# T03 · 首次上线与离线

只在新建的隔离测试服使用。保留正版验证、白名单和 Carpet 原有的权限设置。测试角色和玩家都不授予 OP。这里记录最早的会话测试。当前版本可以直接按[首次上线说明](first-join.md)用 `/minebot bot join MB-Scout` 召回已登记的伙伴。动作与召唤分开，详见[指令速查](../commands.md)。

## 配置

在测试服目录新建 `config/minebot/bots.json`，将下例的 `world` 改为存档目录的末级名称，`owner` 改为已绑定玩家的正版 UUID。示例坐标表示角色脚下所在的空气格。该区块须已加载，有实心地面和两格净空，且没有玩家占位。重启测试服后配置生效。

```json
{
  "bots": [
    {
      "world": "world",
      "id": "00000000-0000-4000-8000-000000000011",
      "owner": "00000000-0000-4000-8000-000000000001",
      "body": "00000000-0000-8000-8000-000000000011",
      "name": "MB-Scout",
      "camp": { "dimension": "minecraft:overworld", "x": 4, "y": 120, "z": 4 }
    }
  ]
}
```

为每个伙伴生成独立的随机 UUID 作为 `id`。把第三组开头的版本位改为 `8`，其余不变，即为 `body`。注册名使用 `MB-` 加 1 至 13 个英文字母、数字或下划线。带连字符的内部名和合成 UUID 固定不变。昵称可以单独设置。服务端会检查在线角色、缓存档案、白名单、管理员和封禁名单，无需向外部服务查询名字。

已存在的角色数据、统计或进度文件会阻止首次上线。T04 起，同一绑定的原版存档通过[离线核验](rejoin.md)后可以重登。不要删除文件来绕过检查。

## 验证

按[构建基线](baseline.md)准备环境，运行 `.\gradlew.bat --offline --console=plain runGameTest --rerun-tasks`，从 `build/test-results/gameTest/results.xml` 核对 `session_test` 用例。

测试模组可在服务器线程调用 `MineBot.sessions(server)`。配置加载中、未配置或加载失败时返回空值。加载成功后，通过 `manager.registry().resolve(owner, "MB-Scout")` 取得已授权的角色 ID，调用 `manager.join(owner, id)`。用 `manager.state(id)` 观察状态，只有 `ONLINE` 时才可通过 `manager.body(id)` 获取已验证的实体。玩家请求离线使用 `manager.leave(owner, id)`。无主人参数的重载仅供服务端清理使用。

2026-12-25 的独立服测试使用两个无 OP 的服务端观察连接。两个连接各收到一次相同实体的生成包。旁观者不能让它加入或离开，主人退出后旁观者收到对应的移除包。另一座隔离世界预置了来源未核实的存档，两端均未收到生成包，存档内容未变。观察连接由单独的测试模组提供，原版客户端的画面仍待人工核对。
