# MineBot 0.3.0 指令速查

在聊天框输入 `/minebot`，**先写英文操作，再写对象和参数**。按 Tab 查看补全。输入 `/minebot help` 看简短帮助，输入 `/minebot help talk` 查一个操作。要立即叫停自己的所有伙伴，用 **`/minebot stop all`**。

## 第一次召唤

单人或局域网原房主在生存模式下逐条发送，关闭作弊也能用。等伙伴上线再改名。这组指令无需模型或密钥。

```text
/minebot join MineBot
/minebot rename MineBot Atlas
/minebot follow Atlas
/minebot status Atlas
/minebot stop Atlas
```

只有原房主的空名单可以用 `join MineBot` 首次登记。想直接用别的名字，可从 `/minebot create Atlas` 开始。已有伙伴用当前名字 `join`。独立服由服主安排绑定或开放创建权限，`join` 只召回已有伙伴。

## 上线、状态和急停

| 指令 | 作用 |
| --- | --- |
| `/minebot status` | 查看自己的队伍、在线数、名额及页码。含离线和冻结成员，每页最多 8 位 |
| `/minebot status all 2` | 查看第 2 页。有下一页时按回执翻页 |
| `/minebot status Atlas` | 查看这位伙伴的状态。在线时含生命、饥饿、维度、装备和任务进度 |
| `/minebot create Nova` | 登记并排队上线。若已登记但未能上线，处理原因后改用 `join` |
| `/minebot join Atlas,Nova` | 叫回两位已登记的伙伴 |
| `/minebot follow Atlas` | 持续跟随你 |
| `/minebot wait Atlas` | 中止行动，留在原地待命 |
| `/minebot return Atlas` | 走回你身边，到达后待命 |
| `/minebot retreat Atlas` | 放弃当前工作，跟着你撤离 |
| `/minebot stop Atlas` | 急停并作废旧任务、搭桥预览和迟到的回复。已发生的挖放与交货保留 |
| `/minebot stop all` | 叫停本人全部伙伴，也取消排队召唤。普通死亡仍会尝试复活 |
| `/minebot leave Atlas` | 停工并保存下线。等待复活时取消自动上线，保留登记 |
| `/minebot resume Atlas` | 补齐物资后复核并继续，或按 AI 停滞提示重新评估。恢复 AI 任务可能继续计费。急停或死亡后的旧任务无法恢复 |

**一次点名多人。** `join`、`leave`、`status`、`stop`、`follow`、`wait`、`return`、`retreat`、`mine`、`deliver`、`bridge` 和 `talk` 都接受单名、`Atlas,Nova` 或 `all`。英文逗号两边不加空格，重复名字只算一次。显式名单先整批核对目标，未知名字会被拒绝。`all` 只从你自己的伙伴中选择适用成员，例如 `join all` 跳过冻结者，`follow all` 只选同维度可跟随的在线伙伴。

**按位置认名字。** 假如伙伴叫 stop，`/minebot follow stop` 会让它跟随。若原主人和伙伴的昵称都叫 Alex，`/minebot limit Alex` 查玩家名额，`/minebot status Alex` 查伙伴。`all` 是保留字。伙伴名不能用玩家选择器，正文提到其他名字也不会扩大指挥范围。

## 名额与名字

每个世界每位主人默认可登记 **1 位**，各维度共用。离线、待复活、极限死亡和冻结都占名额。没有永久删除指令。

| 指令 | 作用 |
| --- | --- |
| `/minebot limit` | 查本人已登记、上限、冻结和可新建数量 |
| `/minebot limit Alex` | 管理员查玩家 Alex 的名额。可换成能核实的玩家 UUID |
| `/minebot limit Alex 2` | 修改玩家 Alex 的上限，接受 0–255 的整数。单机和局域网原房主把 Alex 换成自己的游戏名，等保存成功再创建第二位 |
| `/minebot limit Alex 0` | 冻结这名玩家的全部伙伴，禁止新增和自动上线 |
| `/minebot limit Alex reset` | 恢复默认 1 位 |
| `/minebot rename Atlas Scout` | 改名后用 Scout 下令，保留背包和皮肤 |
| `/minebot resetname Scout` | 恢复这位伙伴的初始名字 |

调低上限会按原登记顺序保留最早的几位，超额者停工并冻结。调高后用 `join` 叫回已解冻者，重新安排任务和施工授权。255 是登记上限，同时在线人数还受机器性能、服务器容量和安全落脚点限制。独立服由控制台、有玩家管理权限的管理员或指定名额管理员调整。调额不会授予指挥权。

独立服须开启正版验证和白名单。服主可在 `config/minebot/bots.json` 中用 `creators` 指定可创建伙伴的玩家 UUID，用 `limitAdministrators` 指定可管理名额的玩家 UUID。省略 `creators` 时，已有静态绑定的主人可以创建。施工时主人和伙伴均需处于生存模式且没有 OP 权限。

## 采铁、交货与搭桥

[单人施工步骤](testing/singleplayer.md#采铁交货和搭桥) · [缺料与安全检查](survival-status.md)

| 指令 | 作用 |
| --- | --- |
| `/minebot work preview` | 原房主预览当前维度内的施工区和名单。以脚下方块为中心，各轴向两侧延伸 16 格。新预览撤销旧授权 |
| `/minebot work confirm` | 核对后确认这次区域授权，有效 10 分钟。名单改变时重新预览 |
| `/minebot work status` | 本地查看范围、成员和剩余时间。独立服已绑定玩家可查脚下是否在服主划定的施工区 |
| `/minebot work off` | 原房主撤销施工授权并中止相关工作 |
| `/minebot mine Atlas iron 3` | 采集准星所指、可见且相连的铁矿石或深层铁矿石，数量必填 1–8。`/minebot mine Atlas,Nova iron 3` 两人合计最多 3 块 |
| `/minebot deliver Atlas` | 在 3.5 格内且通路无阻时抛出本次已捡到、可核实且尚未交付的矿物。走过去拾取 |
| `/minebot bridge Atlas 3` | 对准岸边，按你的水平朝向预览 1–5 格圆石直桥。多人名单只由选中的第一位施工 |
| `/minebot confirm Atlas` | 同一主人在 30 秒内确认 Atlas 最近的手动桥梁预览，限一次 |

**两种确认各管一件事。** `work confirm` 授予区域施工权限。手动 `bridge` 成功生成预览后会取代旧任务，还要用 `confirm Atlas` 才能动工。`talk` 委托的搭桥可以在已授权区域内通过现场检查后直接开工。要先看桥的方向和用量，请用手动指令。独立服由服主配置施工区，来访玩家无法用 `work confirm` 授权。

## 对话和模型

**只想查询就用 `status`。** `talk` 会让模型判断你是提问还是在派活。例如「这里能挖两块吗？」可能触发采矿。数量上限和现场检查仍然生效。单机原房主想禁止改动方块时，先输入 `/minebot work off`，有正在执行的任务再用 `/minebot stop all`。

**工作中插话。** 例如先下令 `/minebot mine Atlas iron 3`，再用 `talk` 问附近情况，等待回复时 Atlas 暂停动作。若模型只回复消息，原任务仍有效且现场安全时可以接着做。识别到“不要挖”这样的否定后会结束旧任务。需要立即停手时直接用 `/minebot stop Atlas`，不依赖模型理解。

只有 `talk` 会发起新的 AI 对话或任务。普通聊天、固定跟随、查询与急停均不调用模型。通过检查的 `talk` 正文会发往已配置的服务，**同一条委托可产生多次计费请求**。不要填写个人信息或密钥。

| 指令 | 作用 |
| --- | --- |
| `/minebot talk Atlas 你有镐吗？` | 问当前情况。收到追问时，用相同名单再发一句 `talk` |
| `/minebot talk Atlas 挖三块铁矿，把捡到的矿物带给我。` | 先授权并对准矿脉。模型可分步安排采集、返回和交货 |
| `/minebot talk Atlas,Nova Follow me.` | 两人共享一轮决策。只想让两人跟随可直接用 `/minebot follow Atlas,Nova` |
| `/minebot model setup` | 原房主打开本机设置窗。只在遮罩输入框填写密钥 |
| `/minebot model status` | 本地查启用状态、请求用量和摘要间隔。独立服仅模型管理员可查看连接状态、UTC 当日用量、余额与间隔。首次核算前或用量失效时显示不可用 |
| `/minebot model test` | 原房主发起一次可能计费的协议测试 |
| `/minebot model interval 10` | 活跃 AI 任务的定时摘要间隔，5–60 秒，默认 10 秒。事件和后续步骤可提前触发请求 |
| `/minebot model limit 100` | 设置本机会话请求总上限，1–1000 次，保留已用次数 |
| `/minebot model off` | 原房主停用模型，取消相关任务并清除会话连接，已发送的请求仍可能收费 |

独立服的连接、限额和使用权由服主配置。详见[模型设置与费用](api-key.md)。

## 皮肤

用 `/minebot skin list` 查目录。假设有 Frostfox，让在线伙伴使用 `/minebot skin set Atlas Frostfox`，再用 `/minebot skin status Atlas` 查验证进度。`/minebot skin reset Atlas` 恢复默认选择。都在[下次上线](appearance.md)生效。

## 旧版指令

旧入口 `/ai` 仅用于兼容旧版固定口令。旧版自然语言不会发起模型任务，请核对提示后自行决定是否使用 `/minebot talk`。新版指令不写花括号，操作放在名字前。
