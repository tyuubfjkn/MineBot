# 伙伴上线时的外观

先按[服主说明](../appearance.md)准备目录。伙伴在线时输入 `/ai MineBot {skin set Frostfox}`，等 `/ai MineBot {skin status}` 显示 `Selected Frostfox for next join.`。等手头的任务结束，再让伙伴正常 `leave`、`join`。主人和旁观者都可以留在服内。选择或重置不会踢人、重生或强行中断任务。主动下线仍会结束当前任务。

## 为什么在上线时应用

26.4 的玩家档案是只读字段，authlib 13.0.85 的属性表使用不可变副本。MineBot 在创建伙伴前等待存档准入和缓存验签，游戏线程仍能处理其他工作。签名检查有两秒超时，失败时用默认外观。上线不会根据外观来源查询游戏名或重新下载玩家档案。验签服务恢复后，可按[缓存复查步骤](../appearance.md)检查状态，再正常重登。

准备就绪后，服务器重新核对主人、绑定和本次上线请求。已取消的请求不能生成角色。它从当前选择中只取已验证的 `textures` 属性，保留原值和签名。纹理中的来源信息也随签名保留。伙伴的 UUID 和注册名来自登记表。验证期间执行过重置，就使用默认外观。背包、盔甲和手持物沿用游戏存档。

对照了 SkinRestorer 26.4 分支的[选择与保存逻辑](https://github.com/Suiranoil/SkinRestorer/blob/00b3ac6a2c0640c798a60302b92c4b25e8c64de7/common/src/main/java/net/lionarius/skinrestorer/skin/SkinService.java#L45-L64)和[按来源取档案的实现](https://github.com/Suiranoil/SkinRestorer/blob/00b3ac6a2c0640c798a60302b92c4b25e8c64de7/common/src/main/java/net/lionarius/skinrestorer/skin/provider/builtin/MojangSkinProvider.java#L79-L101)。它可以在[登录时或稍后应用外观](https://github.com/Suiranoil/SkinRestorer/blob/00b3ac6a2c0640c798a60302b92c4b25e8c64de7/common/src/main/java/net/lionarius/skinrestorer/mixin/PlayerListMixin.java#L41-L64)，[在线更新](https://github.com/Suiranoil/SkinRestorer/blob/00b3ac6a2c0640c798a60302b92c4b25e8c64de7/common/src/main/java/net/lionarius/skinrestorer/util/PlayerUtils.java#L45-L80)涉及移除和重新发送玩家资料、重建实体跟踪以及发送客户端重生数据。MineBot 沿用原版入场通知，避免两个改肤器重复处理同一伙伴。以上只比较源码，未联装测试。

## 服务端复验

在已准备好离线依赖的项目根执行下面的命令。

```powershell
.\gradlew.bat --offline --console=plain runGameTest --rerun-tasks
```

[AppearanceTest](../../src/gametest/java/dev/minebot/AppearanceTest.java) 用本机模拟的外观来源和验签结果，观察两条无界面连接收到的出站玩家资料。可在 `build/test-results/gameTest/results.xml` 查找 `minebot-gametest:appearance_test_appearance_preserves_body`。

| 检查 | 26.4 隔离世界实测 |
| --- | --- |
| 在线选择 | 角色实体保持原样，没有多发玩家初始化资料 |
| 正常下线再上线 | 修复前主人收到的资料缺少纹理。修复后主人和晚加入者收到的 `ADD_PLAYER` 都保留了伙伴 UUID、注册名和同一份模拟签名纹理，来源档案中的额外属性没有混入 |
| 皮肤外层 | 默认设置曾关闭帽子层。修复后伙伴七个原版部件开关都已开启，两条连接的玩家资料均带有显示帽子的标记。主人的资料与帽子设置未变 |
| 生存状态 | 生命值仍为 7，背包逐格一致，铁头盔、磨损 23 点的铁镐和 17 块圆石都保留 |
| 再次上线途中重置 | 主人收到的伙伴资料不再含有旧纹理，背包仍逐格一致 |

## 独立测试服上的交叉检查

本机 26.4 空世界上的 29 次专项启动和 15 次补充复测均通过，共 35 个世界，含 9 次重启。基础组合和另加 Lithium、Essential Commands 的抽样测试都用同一份 MineBot。模组 SHA-256 为 `ebae45ce94813f33d4248dd3f4cca0517fd514adade0389b1070e24f6a9c12f3`。独立探针仅用于本次本机复核，不在发行包内。模拟外观服务记录到 45 次名称查询、44 次档案读取和 52 次验签，模拟模型接口收到 0 次请求。多组并行测试期间日志出现 7 次追赶进度提示，性能需单独测量。

| 场景 | 结果 |
| --- | --- |
| 两位伙伴各选一套 | 在场的两个观察连接和一个晚加入的连接收到对应的签名纹理、登记名、UUID、Tab 列表和帽子标记。对照两组不同的生命、饥饿读数，检查状态所属角色。只重置其中一位后，另一位的皮肤不变 |
| 保持生存状态 | 主测伙伴保留 16 点生命、12 点饥饿值、铁头盔和已用 47 点耐久的铁镐。独立场景使用的初始装备与上面的 GameTest 不同 |
| 关服再开 | 正常缓存通过复查，游戏名查询和来源档案下载均为 0 次。失效签名、删除条目或替换来源都不能沿用旧外观。签名服务暂时失效后可按需复查 |
| 上线途中改变决定 | 重置后使用默认外观。取消上线后，之前的验证结果不会让角色突然出现。急停在上线后仍有效 |
| 故意卡住验签 | 一次实测约 2.10 秒后使用默认外观，另一名伙伴期间仍能上线并接受急停。此处计时从发起上线算起，包含游戏线程调度 |

复核时发现两种计数误差。两次初测把重复收到同一实体编号当作重新登录。另两次诊断要求每次假人离线都触发底层网络断开事件，但主动离线可以直接经过假人的监听器。四次异常均单列，不计入上表。复测对照登录事件、玩家列表的加入与移除、世界中实际存在的玩家和不同实体编号。可重现同一编号显示两次而玩家仅登录一次。正常重登时则能观察到旧角色移除、再加入和新的实体编号。

## 待双端确认

按[原版客户端验收表](vanilla-clients.md)分别记录主人、旁观者和晚加入时的画面。逐项查看身体和手臂模型、皮肤外层、头顶名与状态、Tab 列表、头像、盔甲和手持物，比较两位真人前后的外观。重启后再比较，待多伙伴场景就绪后让两名伙伴选择不同外观，并单独重置其中一位。以上画面均未验收。

缓存里只有签名资料。新客户端仍可能需要下载图片，也可能因网络、缓存或客户端校验显示默认皮肤。未连接真实外观服务，未测真实账号、上传 PNG、披风效果或第三方改肤器兼容性。
