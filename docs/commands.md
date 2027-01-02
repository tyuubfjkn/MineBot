# MineBot 0.6.0 指令速查

在聊天框输入 `/minebot ` 后按 Tab。**先选分组，再选操作和对象**。`/minebot help` 列出全部用法，空名单也能查。用 `/minebot help command` 单看固定指令。Tab 补全目标时会核对权限、名单和在线情况。紧急时用 **`/minebot stop all`** 或 Esc → MineBot → 全部急停。

| 分组 | 示例 | 用途 |
| --- | --- | --- |
| `bot` | `/minebot bot status` | 看名单和名额、召唤、改名、换肤、下线 |
| `command` | `/minebot command follow Atlas` | 直接执行固定动作，恢复已有 AI 任务可能计费 |
| `talk` | `/minebot talk Atlas Is it safe here?` | 提问或委托任务可能计费。单独说 `Stop` 在本地处理 |
| `context` | `/minebot context status Atlas` | 管理自己的对话和容量，全部在游戏端处理，不调用模型 |
| `config` | `/minebot config work status` | 模型和施工区。设置权限取决于世界和身份 |
| `admin` | `/minebot admin limit Alex 2` | 由有权调额的人为玩家设置登记上限 |
| `help` | `/minebot help bot` | 查语法、权限、范围和费用提示 |

## 第一次召唤

单人或局域网原房主在生存模式下逐条发送，关闭作弊也能用。等伙伴上线再改名。这组指令无需模型或密钥。

```text
/minebot bot join MineBot
/minebot bot rename MineBot Atlas
/minebot command follow Atlas
/minebot bot status Atlas
/minebot command stop Atlas
```

只有原房主的空名单可以用 `/minebot bot join MineBot` 首次登记。想直接用别的名字，可从 `/minebot bot create Atlas` 开始。已有伙伴用当前名字 `join`。独立服由服主安排绑定或开放创建权限，`join` 只召回已有伙伴。登记回执表示身份已保存。若没出现，用 `/minebot bot status` 查原因。首次找不到安全位置就移到平地，身份冲突或存档核验失败时先[核对原记录](testing/singleplayer.md#遇到问题)，别重复创建。

## 上线、状态和急停

| 指令 | 作用 |
| --- | --- |
| `/minebot bot status` | 查看自己的队伍、在线数、名额及页码。含离线和冻结成员，每页最多 8 位 |
| `/minebot bot status all 2` | 查看第 2 页。有下一页时按回执翻页 |
| `/minebot bot status Atlas` | 查看这位伙伴的状态。在线时含生命、饥饿、维度、装备和任务进度 |
| `/minebot bot create Nova` | 登记并排队上线。若已登记但未能上线，处理原因后改用 `join` |
| `/minebot bot join Atlas,Nova` | 叫回两位已登记的伙伴 |
| `/minebot command follow Atlas` | 仅主人处于生存模式时可用。近处步行，落后且直路宽敞安全时可冲刺追赶。同维度相距至少 12 格才尝试安全传送 |
| `/minebot command wait Atlas` | 中止行动，留在原地待命 |
| `/minebot command return Atlas` | 生存模式下走回你身边，其他模式下走向下令时附近的安全点。到达后待命 |
| `/minebot command retreat Atlas` | 放弃当前工作。主人处于生存模式时跟随撤离，其他模式下只撤到下令时附近的安全点 |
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
| `/minebot admin limit` | 有名额管理权限的玩家查询自己的上限 |
| `/minebot admin limit Alex` | 管理员查玩家 Alex 的名额。可换成能核实的玩家 UUID |
| `/minebot admin limit Alex 2` | 修改玩家 Alex 的上限，接受 0–255 的整数。单机和局域网原房主把 Alex 换成自己的游戏名，等保存成功再创建第二位 |
| `/minebot admin limit Alex 0` | 冻结这名玩家的全部伙伴，禁止新增和自动上线 |
| `/minebot admin limit Alex reset` | 恢复默认 1 位 |
| `/minebot bot rename Atlas Scout` | 改名后用 Scout 下令，保留背包和皮肤 |
| `/minebot bot resetname Scout` | 恢复这位伙伴的初始名字 |

**等保存完成再看名额。** 调低上限时优先保留最早登记的伙伴，超额者立即停工下线，保存成功后通知冻结。若收到 `Limit not saved`，原上限仍有效。已下线的伙伴不会自动回来。用 `/minebot bot status` 核对名单，再用 `/minebot bot join Nova` 叫回可用的伙伴，把 Nova 换成当前名字。调高上限解冻后也需手动召回，重新安排任务和施工授权。

255 是登记上限，同时在线人数还受机器性能、服务器容量和安全落脚点限制。独立服由控制台、有玩家管理权限的管理员或指定名额管理员调整。调额不会授予指挥权。控制台去掉斜杠，例如 `minebot admin limit Alex 2`，必须写玩家名或 UUID。

独立服须开启正版验证和白名单。服主可在 `config/minebot/bots.json` 中用 `creators` 指定可创建伙伴的玩家 UUID，用 `limitAdministrators` 指定可管理名额的玩家 UUID。省略 `creators` 时，已有静态绑定的主人可以创建。独立服施工时主人和伙伴都不能是 OP。

## 主人与伙伴的游戏模式

主人在生存、创造、冒险和普通旁观模式下都能指挥自己的伙伴。极限模式下的旁观者除外。**持续跟随要求主人处于生存模式**，固定指令和 AI 委托都一样。离开生存模式会停止跟随，切回后重新发 `/minebot command follow Atlas`。只需走回来一次可用 `/minebot command return Atlas`。

有原版 `/gamemode` 权限的人可以用 `/gamemode creative Atlas` 切换在线伙伴的模式。拥有伙伴不会授予这项权限。

- 可填写当前显示名或唯一 UUID。重名时核对提示中的身份，点选目标填入带 UUID 的命令，确认后再发送。
- 原版玩家选择器仍按原版规则解析，可能选中真人。给多人切换旁观时会跳过伙伴，单独指定伙伴切旁观会被拒绝。
- 伙伴可用生存、创造和冒险模式。施工仍要通过区域授权、现场保护和伙伴自身的物品使用检查。 创造伙伴仍要带镐和圆石，挖矿不生成可交付矿物，成功搭桥每格消耗一块圆石。冒险伙伴会优先选择获准的工具和材料，缺少对应权限时会说明原因。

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

**只查进度用 `/minebot bot status Atlas`，无需模型。** 使用 `talk` 时，游戏先判断你在询问、叫停还是改派任务。常见中英文表达可以识别，问号本身不能保证只提问。例如 `Could you mine 2 iron ore?` 可能被当作委托。

| 工作中插话 | 结果 |
| --- | --- |
| `/minebot talk Atlas Stop` | 整句是明确停令（如「停」「停止跟随我」）时，核对在线目标后直接急停，无需模型或余额。不能用「继续」找回已停的任务 |
| `/minebot talk Atlas What are you doing?` | 识别为提问时暂停动作，回复不能新增步骤。原任务还有效、没有待澄清事项且现场安全时才可继续 |
| `/minebot talk Atlas Something else` | 意思不明确时暂停等你说清楚。再问进度不会解除暂停。要继续原任务可明确说 `/minebot talk Atlas Continue`，仍会复核，也可能计费 |
| `/minebot talk Atlas Come back` | 识别为改派时先撤销旧任务，再请求新安排。即使额度不足或服务失败，旧任务也不会自己恢复 |

紧急时直接用 `/minebot stop all`，也能取消排队召唤。不要把停令和新任务混在一句里。

中文也可用 `/minebot talk Atlas 停一停` 本地停手、用 `/minebot talk Atlas 你挖了多少铁` 询问进度。“不挖了”会叫停，“不挖了？”按提问处理。提问可能消耗请求额度。有紧急危险时，`/minebot stop all` 不依赖自然语言判断。

问“请问铁矿在哪里？”不会给出采矿许可。“不要停止跟随我”和“别停 ，继续跟我”只能接续匹配的安全任务。如果已经停下，用 `/minebot command follow Atlas` 重新下令。

**做一半想少挖一些**，就对同一队伍明确说总数。例如 Atlas 原定挖 8 块铁、游戏已确认挖了 3 块，这时用 `/minebot talk Atlas 总共5块就够了` 或 `/minebot talk Atlas 5 blocks total`，本次最多再挖 2 块。已经达到新上限时会停下。只有仍有效的同一工作才能调低总数，不能用这句话增加工作量、扩大施工区或从记忆重开任务。需要重新安排剩余步骤时仍可能调用模型。

只有 `talk` 会发起新的 AI 对话或任务。普通聊天、固定跟随、查询与急停均不调用模型。模型测试和恢复已有 AI 任务可能另发请求。需要模型处理的 `talk` 正文会发往已配置的服务，**同一条委托可产生多次计费请求**。不要填写个人信息或密钥。

| 指令 | 作用 |
| --- | --- |
| `/minebot talk Atlas Do you have a pickaxe?` | 问当前情况。收到追问时，用相同名单再发一句 `talk` |
| `/minebot talk Atlas Mine 3 iron ore and bring me the drops.` | 先授权并对准矿脉。模型可分步安排采集、返回和交货 |
| `/minebot talk Atlas,Nova Follow me.` | 两人共享一轮决策。只想让两人跟随可直接用 `/minebot command follow Atlas,Nova` |
| `/minebot config model setup` | 原房主打开本机设置窗。地址和密钥都在窗口中填写，勿发到聊天框 |
| `/minebot config model status` | 本地查启用状态、请求用量和摘要间隔。独立服仅模型管理员可查看连接状态、UTC 当日用量、余额与间隔。首次核算前或用量失效时显示不可用 |
| `/minebot config model test` | 原房主发起一次可能计费的协议测试 |
| `/minebot config model interval 10` | 活跃 AI 任务的定时摘要间隔，5–60 秒，默认 10 秒。事件和后续步骤可提前触发请求 |
| `/minebot config model limit 100` | 设置本机会话请求总上限，1–1000 次，保留已用次数 |
| `/minebot config model off` | 原房主停用模型，取消相关任务并清除会话连接，已发送的请求仍可能收费 |

独立服的连接、限额和使用权由服主配置。详见[模型设置与费用](api-key.md)。

## 管理上下文

**全部 `context` 指令都不调用模型，不占请求次数，结果只回给下令的玩家。** 用 `/minebot help context` 查语法。只能选择本人在线且未冻结的伙伴，控制台不能代查。模型关闭时仍可调上限、清空记录，但看不到先前接口的对话和摘要。

| 指令 | 作用 |
| --- | --- |
| `/minebot context status Atlas` | 查设置上限、当前有效上限、近期对话估算用量、轮数、摘要条数和存档写入状态 |
| `/minebot context show Atlas` | 看近期摘要和对话节选。只显示一部分，过滤过的文字可能显示为 `[redacted]` |
| `/minebot context limit Atlas 16384` | 设上下文上限，填 8192–65536 的整数，默认 65536。本人这份名单在各接口共用设置上限。要改请求次数请用 `config model limit` |
| `/minebot context compact Atlas` | 在本地把较早的对话缩成话题摘录。原话可能丢失，摘录也只保留到本次会话结束 |
| `/minebot context transfer Atlas` | 换接口后申请转交上一接口的偏好和任务摘要。先核对接口、伙伴名单和[转交范围](api-key.md#换接口时怎样转交摘要) |
| `/minebot context confirm Atlas` | 在申请后 30 秒内确认，主人、名单和前后两个接口须保持一致。合并允许转交的记录，保留当前任务，不转交对话轮次或施工权限 |
| `/minebot context clear Atlas` | 立即清空内存中这份名单在所有接口的对话和摘要，恢复默认容量，取消匹配的 AI 任务并丢弃迟到的回复。用 `status` 核对存档是否已同步 |

**转交前请留意隐私。** 偏好可能逐字保留“记住”后面的文字，包括 `show` 未显示的内容。确认后，后续请求可能将这些记录发给新接口。

**想让伙伴全部停手，请先用 `/minebot stop all`。** 清空个人提问后，此前被提问暂停的固定指令或另一份名单的任务，仍可能在安全检查通过后继续。继续执行的 AI 任务可能产生新的请求。

**名单必须完全相同。** 对话按世界、主人、伙伴身份组合和完整接口地址分开。`Atlas,Nova` 与 `Nova,Atlas` 共用一份，`Atlas` 单独一份。`all` 取当下可用的在线名单。要清除双人会话，请等两人都在线再用 `/minebot context clear Atlas,Nova`。只清 Atlas 不会清双人会话，清双人会话也保留各自的单独记录。

**说出偏好。** 例如 `/minebot talk Atlas 请记住，挖铁时优先安全` 或 `/minebot talk Atlas Remember I prefer stone bricks`。这两条属于 `talk`，**可能计费**。带“记住”“帮我记住”“记一下”或“Please remember”前缀的偏好不授权新动作。要当场开始挖矿，另发明确的任务指令。

**核对保存和清除。** 用 `show` 查看近期记录，再用 `status` 确认磁盘同步结果。明确要求记住且通过过滤的偏好可随世界保存。模型口头说“记住了”不能证明写入成功。遇到“存档记忆不可用”时，清除前的记录可能在重启后恢复，参见[存档与隐私](api-key.md#上下文存在哪里)。

## 皮肤

用 `/minebot bot skin list` 查目录。假设有 Frostfox，让在线伙伴使用 `/minebot bot skin set Atlas Frostfox`，再用 `/minebot bot skin status Atlas` 查验证进度。`/minebot bot skin reset Atlas` 恢复默认选择。都在[下次上线](appearance.md)生效。

## 旧版指令

- 0.3.0 的扁平写法仍可用。例如 `/minebot follow Atlas` 等同于 `/minebot command follow Atlas`。旧 `/minebot limit` 仍查本人，推荐用 `/minebot bot status`。同一连接首次成功使用旧写法时提示新语法。Tab 以新分组为准，`/minebot stop all` 继续作为急停捷径。
- **0.5.0 已移除 `/ai`**，不再提供别名、迁移提示或自动转发。跟随改用 `/minebot command follow Atlas`，恢复用 `/minebot command resume Atlas`（恢复 AI 任务可能计费）。对话请明确使用 `/minebot talk Atlas …`。
