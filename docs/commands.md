# MineBot 0.4.0 指令速查

在聊天框输入 `/minebot ` 后按 Tab。**先选分组，再选操作和对象**。帮助和补全会按权限、名单及在线情况筛选。输入 `/minebot help` 看当前入口。如果还没有在线伙伴，先用 `bot`，等上线后再试 `/minebot help command`。紧急时用 **`/minebot stop all`** 或 Esc → MineBot → 全部急停。

| 分组 | 示例 | 用途 |
| --- | --- | --- |
| `bot` | `/minebot bot status` | 看名单和名额、召唤、改名、换肤、下线 |
| `command` | `/minebot command follow Atlas` | 直接执行固定动作，恢复已有 AI 任务可能计费 |
| `talk` | `/minebot talk Atlas 附近安全吗？` | 把正文交给模型，可能行动并计费 |
| `config` | `/minebot config work status` | 模型和施工区。设置权限取决于世界和身份 |
| `admin` | `/minebot admin limit Alex 2` | 由有权调额的人为玩家设置登记上限 |
| `help` | `/minebot help bot` | 查当前可用操作和参数 |

## 第一次召唤

单人或局域网原房主在生存模式下逐条发送，关闭作弊也能用。等伙伴上线再改名。这组指令无需模型或密钥。

```text
/minebot bot join MineBot
/minebot bot rename MineBot Atlas
/minebot command follow Atlas
/minebot bot status Atlas
/minebot command stop Atlas
```

只有原房主的空名单可以用 `/minebot bot join MineBot` 首次登记。想直接用别的名字，可从 `/minebot bot create Atlas` 开始。已有伙伴用当前名字 `join`。独立服由服主安排绑定或开放创建权限，`join` 只召回已有伙伴。 登记回执表示身份已保存。若没出现，用 `/minebot bot status` 查原因。首次找不到安全位置就移到平地，身份冲突或存档核验失败时先[核对原记录](testing/singleplayer.md#遇到问题)，别重复创建。

## 上线、状态和急停

| 指令 | 作用 |
| --- | --- |
| `/minebot bot status` | 查看自己的队伍、在线数、名额及页码。含离线和冻结成员，每页最多 8 位 |
| `/minebot bot status all 2` | 查看第 2 页。有下一页时按回执翻页 |
| `/minebot bot status Atlas` | 查看这位伙伴的状态。在线时含生命、饥饿、维度、装备和任务进度 |
| `/minebot bot create Nova` | 登记并排队上线。若已登记但未能上线，处理原因后改用 `join` |
| `/minebot bot join Atlas,Nova` | 叫回两位已登记的伙伴 |
| `/minebot command follow Atlas` | 近处走路跟随。同维度相距至少 12 格才尝试安全传送。你在同一连接重生后，活着的跟随伙伴不用重新召唤 |
| `/minebot command wait Atlas` | 中止行动，留在原地待命 |
| `/minebot command return Atlas` | 走回你身边，到达后待命 |
| `/minebot command retreat Atlas` | 放弃当前工作，跟着你撤离 |
| `/minebot command stop Atlas` | 急停并作废旧任务、搭桥预览和迟到的回复。已发生的挖放与交货保留 |
| `/minebot stop all` | 叫停本人全部伙伴，也取消排队召唤。普通死亡仍会尝试复活 |
| `/minebot bot leave Atlas` | 停工并保存下线。等待复活时取消自动上线，保留登记 |
| `/minebot command resume Atlas` | 补齐物资后复核并继续，或按 AI 停滞提示重新评估。恢复 AI 任务可能继续计费。急停或死亡后的旧任务无法恢复 |

**一次点名多人。** `join`、`leave`、`status`、`stop`、`follow`、`wait`、`return`、`retreat`、`mine`、`deliver`、`bridge` 和 `talk` 都接受单名、`Atlas,Nova` 或 `all`。英文逗号两边不加空格，重复名字只算一次。显式名单先整批核对目标，未知名字会被拒绝。`all` 只从你自己的伙伴中选择适用成员，例如 `join all` 跳过冻结者，`follow all` 只选同维度可跟随的在线伙伴。

**按位置认名字。** 假如伙伴叫 stop，`/minebot command follow stop` 会让它跟随。查玩家 Alex 的名额用 `/minebot admin limit Alex`，查一位叫 Atlas 的伙伴用 `/minebot bot status Atlas`。`all` 是保留字。伙伴名不能用玩家选择器，正文提到其他名字也不会扩大指挥范围。

**死亡时**，主人原来的施工、交货、模型任务和本机施工授权作废，待命与急停保留。伙伴自己在普通生存中死亡会自动尝试复活并待命。详情见[跟随和复活](survival-status.md#主人死亡与跟随)。

## 名额与名字

每个世界每位主人默认可登记 **1 位**，各维度共用。离线、待复活、极限死亡和冻结都占名额。没有永久删除指令。

| 指令 | 作用 |
| --- | --- |
| `/minebot bot status` | 查本人已登记、上限、冻结和可新建数量 |
| `/minebot admin limit Alex` | 管理员查玩家 Alex 的名额。可换成能核实的玩家 UUID |
| `/minebot admin limit Alex 2` | 修改玩家 Alex 的上限，接受 0–255 的整数。单机和局域网原房主把 Alex 换成自己的游戏名，等保存成功再创建第二位 |
| `/minebot admin limit Alex 0` | 冻结这名玩家的全部伙伴，禁止新增和自动上线 |
| `/minebot admin limit Alex reset` | 恢复默认 1 位 |
| `/minebot bot rename Atlas Scout` | 改名后用 Scout 下令，保留背包和皮肤 |
| `/minebot bot resetname Scout` | 恢复这位伙伴的初始名字 |

**等保存完成再看名额。** 调低上限时优先保留最早登记的伙伴，超额者立即停工下线，保存成功后通知冻结。若收到 `Limit not saved`，原上限仍有效。已下线的伙伴不会自动回来。用 `/minebot bot status` 核对名单，再用 `/minebot bot join Nova` 叫回可用的伙伴，把 Nova 换成当前名字。调高上限解冻后也需手动召回，重新安排任务和施工授权。

255 是登记上限，同时在线人数还受机器性能、服务器容量和安全落脚点限制。独立服由控制台、有玩家管理权限的管理员或指定名额管理员调整。调额不会授予指挥权。控制台去掉斜杠，例如 `minebot admin limit Alex 2`，必须写玩家名或 UUID。旁观者不能指挥。

独立服须开启正版验证和白名单。服主可在 `config/minebot/bots.json` 中用 `creators` 指定可创建伙伴的玩家 UUID，用 `limitAdministrators` 指定可管理名额的玩家 UUID。省略 `creators` 时，已有静态绑定的主人可以创建。施工时主人和伙伴均需处于生存模式且没有 OP 权限。

## 采铁、交货与搭桥

[单人施工步骤](testing/singleplayer.md#采铁交货和搭桥) · [缺料与安全检查](survival-status.md)

| 指令 | 作用 |
| --- | --- |
| `/minebot config work preview` | 原房主预览当前维度内的施工区和名单。以脚下方块为中心，各轴向两侧延伸 16 格。新预览撤销旧授权 |
| `/minebot config work confirm` | 核对后确认这次区域授权，有效 10 分钟。名单改变时重新预览 |
| `/minebot config work status` | 本地查看范围、成员和剩余时间。独立服已绑定玩家可查脚下是否在服主划定的施工区 |
| `/minebot config work off` | 原房主撤销施工授权并中止相关工作 |
| `/minebot command mine Atlas iron 3` | 采集准星所指、可见且相连的铁矿石或深层铁矿石，数量必填 1–8。`/minebot command mine Atlas,Nova iron 3` 两人合计最多 3 块 |
| `/minebot command deliver Atlas` | 在 3.5 格内且通路无阻时抛出本次已捡到、可核实且尚未交付的矿物。走过去拾取 |
| `/minebot command bridge Atlas 3` | 对准岸边，按你的水平朝向预览 1–5 格圆石直桥。多人名单只由选中的第一位施工 |
| `/minebot command confirm Atlas` | 同一主人在 30 秒内确认 Atlas 最近的手动桥梁预览，限一次 |

**两种确认各管一件事。** `/minebot config work confirm` 授予区域施工权限。手动 `bridge` 成功生成预览后会取代旧任务，还要用 `/minebot command confirm Atlas` 才能动工。`talk` 委托的搭桥可以在已授权区域内通过现场检查后直接开工。要先看桥的方向和用量，请用手动指令。独立服由服主配置施工区，来访玩家无法用 `/minebot config work confirm` 授权。

## 对话和模型

**只想查询就用 `status`。** `talk` 会让模型判断你是提问还是在派活。例如「这里能挖两块吗？」可能触发采矿。数量上限和现场检查仍然生效。单机原房主想禁止改动方块时，先输入 `/minebot config work off`，有正在执行的任务再用 `/minebot stop all`。

**工作中插话。** 例如先下令 `/minebot command mine Atlas iron 3`，再用 `talk` 问附近情况，等待回复时 Atlas 暂停动作。若模型只回复消息，原任务仍有效且现场安全时可以接着做。识别到“不要挖”这样的否定后会结束旧任务。需要立即停手时直接用 `/minebot command stop Atlas`，不依赖模型理解。

只有 `talk` 会发起新的 AI 对话或任务。普通聊天、固定跟随、查询与急停均不调用模型。模型测试和恢复已有 AI 任务可能另发请求。通过检查的 `talk` 正文会发往已配置的服务，**同一条委托可产生多次计费请求**。不要填写个人信息或密钥。

| 指令 | 作用 |
| --- | --- |
| `/minebot talk Atlas 你有镐吗？` | 问当前情况。收到追问时，用相同名单再发一句 `talk` |
| `/minebot talk Atlas 挖三块铁矿，把捡到的矿物带给我。` | 先授权并对准矿脉。模型可分步安排采集、返回和交货 |
| `/minebot talk Atlas,Nova Follow me.` | 两人共享一轮决策。只想让两人跟随可直接用 `/minebot command follow Atlas,Nova` |
| `/minebot config model setup` | 原房主打开本机设置窗。只在遮罩输入框填写密钥 |
| `/minebot config model status` | 本地查启用状态、请求用量和摘要间隔。独立服仅模型管理员可查看连接状态、UTC 当日用量、余额与间隔。首次核算前或用量失效时显示不可用 |
| `/minebot config model test` | 原房主发起一次可能计费的协议测试 |
| `/minebot config model interval 10` | 活跃 AI 任务的定时摘要间隔，5–60 秒，默认 10 秒。事件和后续步骤可提前触发请求 |
| `/minebot config model limit 100` | 设置本机会话请求总上限，1–1000 次，保留已用次数 |
| `/minebot config model off` | 原房主停用模型，取消相关任务并清除会话连接，已发送的请求仍可能收费 |

独立服的连接、限额和使用权由服主配置。详见[模型设置与费用](api-key.md)。

## 皮肤

用 `/minebot bot skin list` 查目录。假设有 Frostfox，让在线伙伴使用 `/minebot bot skin set Atlas Frostfox`，再用 `/minebot bot skin status Atlas` 查验证进度。`/minebot bot skin reset Atlas` 恢复默认选择。都在[下次上线](appearance.md)生效。

## 旧版指令

- 0.3.0 的扁平写法仍可用。例如 `/minebot follow Atlas` 等同于 `/minebot command follow Atlas`。旧 `/minebot limit` 仍查本人，推荐用 `/minebot bot status`。同一连接首次成功使用旧写法时提示新语法。Tab 以新分组为准，`/minebot stop all` 继续作为急停捷径。
- 旧 `/ai Atlas {follow}` 只按固定口令处理。拼错操作或把自然语言放进旧入口，只会得到提示，不会自动改成付费对话。要发给模型请明确写 `/minebot talk Atlas …`。
- 旧 `/ai Atlas {resume}` 可在补给后恢复固定任务，不请求模型。若要恢复的是 AI 任务，这条旧口令会被拒绝并提示费用。接受可能继续计费后，用 `/minebot command resume Atlas`。旧 `/minebot resume Atlas` 也保留这个可能计费的行为。
