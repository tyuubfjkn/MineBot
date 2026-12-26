# MineBot · 英文指令速查

[入门讲解](MineBot-入门讲解.md) · [设计方案](minebot-v0.3.md)

**每次输入 `/ai [BotName] {message}`**。把 `[BotName]` 换成当前名字，不输入方括号。保留英文花括号，里面填写英文口令或一句话。即使只有一个伙伴也要点名。

从[示例配置](testing/first-join.md)开始时，第一条可以输入 `/ai MB-Scout {rename MineBot}`。当前已接入上线、改名、查询、[跟随和撤离](testing/navigation.md)、[急停](testing/stopping.md)、[补给续作](testing/supplies.md)、[采铁](testing/mining.md)、[交货](testing/delivery.md)和[短桥](testing/bridge.md)。下表也列出开发中的玩法，[项目主页](../README.md)记录实际进度。

普通聊天不会送给模型。名字不存在、没有权限、缺少花括号或内容为空时，服务器只提示用法。固定口令也不调用模型。只有通过检查的自然语言请求才需要推理。

收到 `Request pending.` 后，输入 `/ai MineBot {status}` 查看已经等了几秒。输入 `/ai MineBot {stop}` 立即撤销，晚到的回复就不能开工。等候期间可以随时问 `/ai MineBot {Why did you stop?}`，它只读取本地记录。详见[等待、改口和错误提示](testing/pending.md)。

## 单个伙伴

| 游戏里输入 | 作用 |
| --- | --- |
| `/ai MineBot {join}` | 让已绑定的伙伴上线 |
| `/ai MineBot {leave}` | 结束任务并下线 |
| `/ai Scout {rename MineBot}` | 如果当前名是 Scout，用它改名为 MineBot，此后用新名字发令 |
| `/ai MineBot {resetname}` | 恢复角色原来的游戏名 |
| `/ai MineBot {status}` | 查询当前任务和等待原因。服主可看[模型连接状态](api-key.md)，不会触发付费测试 |
| `/ai MineBot {follow}` | 持续跟随你 |
| `/ai MineBot {wait}` | 留在原地等新指令 |
| `/ai MineBot {resume}` | [补齐所需物资](survival-status.md)后，复核并继续因缺料暂停的步骤。搭桥要重新确认，急停后不可恢复 |
| `/ai MineBot {return}` | 回到你身边，到达后待命 |
| `/ai MineBot {retreat}` | 放弃当前任务，跟随你撤离 |
| `/ai MineBot {stop}` | 急停，清除该伙伴的动作、待处理的模型请求和施工确认 |
| `/ai MineBot {mine iron 3}` | 从你指向的铁矿脉中最多挖 3 块，数量可选 1–8 |
| `/ai MineBot {deliver}` | 在主人 3.5 格以内[抛出本次已捡到、尚未交付的矿物](testing/delivery.md) |
| `/ai MineBot {bridge 5}` | [指向岸边](testing/bridge.md)，按当前水平朝向预览一座 5 格长的圆石直桥，长度可选 1–5 |
| `/ai MineBot {confirm}` | 主人在 30 秒内确认指定伙伴最新的预览。确认只生效一次 |

## 皮肤与外观

| 游戏里输入 | 作用 |
| --- | --- |
| `/ai MineBot {skin list}` | 显示[服主准备的皮肤库](appearance.md) |
| `/ai MineBot {skin set Frostfox}` | 在线时检查目录中的 Frostfox 并保存选择 |
| `/ai MineBot {skin status}` | 查看下次上线使用的外观和检查进度 |
| `/ai MineBot {skin reset}` | 清除选择，下次上线使用默认外观 |

## 多个伙伴

多个名字用英文逗号分隔，逗号两侧不加空格。`all` 代表你有权控制的所有伙伴。以下示例假定你已[登记并分别叫来两名伙伴](testing/team.md)，分别叫 MineBot 和 Nova。

```text
/ai MineBot {follow}
/ai Nova {wait}
/ai MineBot,Nova {follow}
/ai all {follow}
/ai MineBot {stop}
/ai Nova {status}
/ai all {stop}
/ai all {leave}
```

`/ai MineBot {stop}` 只停指定伙伴。`/ai all {stop}` 停止你有权控制的所有伙伴，无需等模型回复。即使你在等多人任务的回复，也可以先停一位，其他人的任务继续。

名单里的同一个名字只算一次。有空项、陌生名字或别人的伙伴时，整条指令都会被拒绝。可一起下达 `follow`、`return`、`retreat`、`wait`、`stop`、`status`、`deliver` 和 `leave`。上线、改名、恢复原名、皮肤管理、缺料续作和确认搭桥时只点名一位。这样可以明确谁要上线、换肤或动用背包。

| 多人施工口令 | 谁动手 |
| --- | --- |
| `/ai MineBot,Nova {mine iron 3}` | 最多一共挖 3 块。矿足够时，MineBot 负责 2 块，Nova 负责 1 块。停下一位不会增加另一位的份额 |
| `/ai MineBot,Nova {bridge 3}` | 只有名单第一位 MineBot 预览一座三格桥。看过位置和材料后，单独输入 `/ai MineBot {confirm}` |

给两人留出收取矿物和投掷物品的空间。详见[两名伙伴分矿、搭桥和让路](testing/reservations.md)。

## 英文自然语言

服主先[配置模型和用量](api-key.md)。想验证连接，先试 `/ai MineBot {Please follow me.}`。第一次用一句话采铁，请参照[站位和拾取说明](testing/english.md)。多人分工时，把两个名字都写在花括号前，再在里面用英文分别说清要做的事。先把准星对准被允许开采的铁矿。

```text
/ai MineBot {Mine three blocks from this iron vein, then come back and give me the drops.}
/ai MineBot,Nova {MineBot, mine the iron block I'm pointing at. Nova, follow me.}
/ai MineBot {Why did you stop?}
/ai MineBot {Why can't you get through?}
```
