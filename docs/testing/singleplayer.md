# MineBot 0.6.0 单人生存与局域网

先按[安装与撤回](#安装与撤回)核对实例，在新的单人生存世界练习。关闭作弊也能操作。**从召唤到采铁、交货和手动搭桥都不需要模型或 API 密钥。**

**从 0.5.0 升级**时先备份。原有分组指令继续使用，`/ai` 已移除，不会转发。用 `/minebot help` 查看完整用法，空名单也能查。本文是操作指南，验证范围见 [0.6.0 上下文记录](context-0.6.md)和[上一版交互测试](interaction-0.5.md)。

## 第一次玩

在身边留出一块无人占用的实心平地，上方空出两格。按 `T` 打开聊天，逐条输入。等伙伴出现再发送下一条。

```text
/minebot bot join MineBot
/minebot command follow MineBot
/minebot bot status MineBot
/minebot command stop MineBot
```

跟随时先沿平地走几步，再查状态。急停后走开几步，观察伙伴是否停止跟随。刹停时可能因惯性短暂滑动。近处步行，落后且前方直路宽敞安全时可能冲刺。同维度相距至少 12 格才尝试传到安全空位。你死亡后，存活伙伴仍会受伤。同一连接重生、仍处于生存模式且权限有效时，固定指令下达的持续跟随、待命或急停状态保留，无需再发 `join`。AI 跟随任务、施工和交货已中止，旧模型回复作废。[两种死亡如何处理](../survival-status.md#主人死亡与跟随)

想让它下线就用 `/minebot bot leave MineBot`。等 `/minebot bot status` 显示离线后，用 `/minebot bot join MineBot` 再叫回来。正常下线后从上次位置恢复，原任务已结束。普通死亡另走[自动复活流程](../survival-status.md#伙伴死亡后)。

在新世界，原房主首次 `/minebot bot join MineBot` 会登记伙伴。你的游戏名也叫 MineBot 时，改用 `/minebot bot create Atlas`，后面的示例直接使用 Atlas。已有名单时先用 `/minebot bot status`，按当前昵称召回。

## 用面板观察和急停

按 `Esc` 打开 MineBot。用「上一页」「下一页」查看成员，顶部显示在线数和异常数。「帮助」显示常用指令。**「全部急停」会叫停自己的整个队伍**，和当前翻到哪位无关。只停一人时，在聊天里发送 `/minebot command stop MineBot`。

单机暂停时可以在面板提交全部急停，提交后会回到游戏。局域网开放后，菜单里世界仍在运行。召唤、改名、换肤、授权和模型设置都从 `/minebot` 指令进入。按 Tab 先选分组，再选操作和名字。目标补全取决于权限和在线情况。用 `/minebot help command` 查固定动作。没有面板时可直接用 `/minebot stop all`。

## 第二名伙伴、改名与皮肤

后文假设你把第一位改名为 Atlas。如果已经用 `create Atlas` 登记，跳过改名。

```text
/minebot bot rename MineBot Atlas
/minebot bot status Atlas
/minebot bot status
```

同一世界每位主人默认可登记 **1 位**。离线、换维度、死亡和改名都不会腾出名额。想带第二位，把下面的 Alex 换成自己的玩家名。等待上限保存成功后创建 Nova，等两人都上线再一起指挥。

```text
/minebot admin limit Alex 2
/minebot bot create Nova
/minebot command follow Atlas,Nova
/minebot stop all
```

- 上限接受 0–255 的整数。`/minebot admin limit Alex reset` 恢复默认 1，先登记的 Atlas 保留使用资格，Nova 冻结。旧存档超额的伙伴也按登记顺序冻结。调回 2 后用 `/minebot bot join Nova` 叫回，已有登记无需重新创建。
- `/minebot bot skin list` 查[可选皮肤](../appearance.md#服主如何准备皮肤)。目录里有 Frostfox 时，给在线的 Atlas 发 `/minebot bot skin set Atlas Frostfox`。等 `/minebot bot skin status Atlas` 确认已选好，下次上线才生效。皮肤验证可能联网。

## 采铁交货和搭桥

**默认不能改方块。** 站在准备施工的位置，发 `/minebot config work preview`。逐项核对维度、边界和伙伴名单。确认合适后再发 `/minebot config work confirm`。随时用 `/minebot config work status` 查看剩余时间，或用 `/minebot config work off` 撤权停工。

- 以预览时脚下的方块为中心，X、Y、Z 各向两侧延伸 16 格，含边界共 33 × 33 × 33 格。范围固定。预览保留 10 分钟，确认后授权 10 分钟。两段都按现实时间计时。
- 重新预览会撤销旧权限。确认前若成员或名字变化，要重新预览。新建或解冻的伙伴需重新授权。主人死亡、换维度、退出世界或开放局域网后重新检查并授权。
- 只在同维度、已加载、允许交互且现场安全时施工。撤权后要重新授权并安排剩余工作。走路和交货无需施工授权。

下面按生存伙伴练习。创造伙伴也需要合适的镐，挖掉铁矿没有原版生存掉落，搭桥仍按实际放置的格数消耗圆石。冒险伙伴的物品还要允许在对应位置破坏或放置。

### 采铁和交货

1. 把一把能采铁的镐丢给 Atlas，确认它捡到并有空位。第一次可准备一把耐久充足的石镐。
2. 在够得着的距离对准露出的铁矿石或深层铁矿石。要挖三块，先找三块都能看见、彼此以面相连且在授权区内的矿。发 `/minebot command mine Atlas iron 3`。每次可指定 1–8 块。两人用 `/minebot command mine Atlas,Nova iron 3` 时，合计最多三块。
3. 等采集结束，核对已挖和已拾取数量。缺镐时先补给，等 `Ready` 后发 `/minebot command resume Atlas`。有人站上矿块或目标被替换时，先看[停工原因](../survival-status.md)，再决定是否重新指定剩余目标。
4. 发 `/minebot command return Atlas`。等它走到你 3.5 格内，前方无人遮挡，再发 `/minebot command deliver Atlas`。它只抛出可核实、已收集且尚未交付的本次采矿收益。你还需自己捡起。

### 手动搭三格直桥

选一道三格宽的干沟。起点和整段桥面都要在工作区内。让 Atlas 捡到三块圆石，桥头和桥线上都别站人。

1. 起点用石头、圆石、泥土、草方块、深板岩或石砖。桥位须为空气，每格上方留两格空气，避开相邻的水、熔岩和上方会掉落的方块。
2. 从岸边后退约两格，面朝对岸，准星对准岸边最后一块石头的顶面，发送 `/minebot command bridge Atlas 3`。桥沿当前水平朝向延伸。长度可选 1–5 格，每格一块圆石。手动多人名单只安排第一位施工。
3. 核对起止位置、方向和用量。同一主人在 **30 秒内** 用 `/minebot command confirm Atlas` 确认，限一次。预览成功会结束该伙伴的旧任务。预览过期、现场变化或停止后，请重新预览。补齐材料并用 `resume` 继续后，按新预览确认。

**区域授权和桥梁确认分开。** `/minebot config work confirm` 在指定区域内授予施工权限，`/minebot command confirm Atlas` 只接受 Atlas 当前的手动桥梁预览。通过 `talk` 委托的桥可以在授权区内通过检查后直接开工。希望逐桥确认时，使用手动指令。

## 可选模型与费用

原房主用 `/minebot config model setup` 打开本机窗口，填写可信的完整 HTTPS 接口地址、模型标识、密钥和会话次数上限。不要把地址或密钥发到聊天框。只在遮罩框输入密钥。点「核对目标」，逐页确认后点「确认并启用」。`/minebot config model status` 查用量，`/minebot config model test` 可选且可能收费。

```text
/minebot talk Atlas Do you have a pickaxe?
```

**只查伙伴状态时请用 `/minebot bot status Atlas`。** 识别为提问时暂停原动作，不能新增任务。带请求语气的问句仍可能被识别为委托。`/minebot talk Atlas Stop` 整句叫停在线伙伴，无需模型。改派会先取消旧任务，即使新请求失败也不会恢复。想先关闭单机施工权限，可用 `/minebot config work off`。

需要模型处理的正文、同一名单的近期对话、偏好、任务与现场摘要可能发给所选服务商。历史越长，输入费用可能越高。任务期间默认每 10 秒更新，还可能因现场变化、后续步骤和连接重试增加请求。设置 `/minebot config model limit 5` 可把本次会话请求总上限改成 5，已用次数保留。恢复 AI 任务也可能继续计费。

`/minebot config model off` 停用连接并终止相关 AI 任务，已经发送的请求仍可能收费。同一连接死亡时暂停模型访问，重生核验后保留剩余额度，不重发旧请求。退出、换主或开放局域网会清除本机连接。同一会话只换模型时，保持地址和密钥框不动即可复用当前密钥，近期对话保留，旧任务取消。换接口默认隔离，详见[转交摘要与费用](../api-key.md#换接口时怎样转交摘要)。

## 试用上下文

等 Atlas 在线后，先查默认上限，再把它调到 16K，最后检查新上限。模型关闭也能做，下面三条都不消耗模型额度。

```text
/minebot context status Atlas
/minebot context limit Atlas 16384
/minebot context status Atlas
```

默认上限为 65536，可填 8192–65536 的整数。换接口后，同一份名单沿用设置上限。当前模型的有效上限可能更低，对话用量为估算值。改回默认用 `/minebot context limit Atlas 65536`。

若已启用模型并愿意承担费用，在 Atlas 空闲时发 `/minebot talk Atlas 记住我喜欢石砖`，收到回复后用 `/minebot context show Atlas` 查摘要。正常保存退出后，回到同一世界，叫回 Atlas，重新启用同一接口再查。通过过滤的偏好、最近任务和已核实进度及容量设置可随世界保存。普通对话和话题摘录随会话结束清除，旧任务不会自动恢复。

**只想调整容量就用 `limit`。** `/minebot context clear Atlas` 会清除这份名单在各接口的记录和设置，并停止匹配的 AI 任务。看到内存已清空后，用 `/minebot context status Atlas` 查磁盘是否已同步。双人对话另用 `/minebot context clear Atlas,Nova`，再查同一名单的状态。[全部上下文指令](../commands.md#管理上下文)

## 联机和权限

原房主在生存、创造、冒险和普通旁观模式下都可指挥。极限模式旁观者除外。**持续跟随仅限主人处于生存模式**，离开生存模式即停止，切回后重新下令。切换伙伴模式仍需[原版 `/gamemode` 权限](../appearance.md#用显示名切换伙伴模式)。

| 场景 | 谁可以操作 |
| --- | --- |
| 单人转局域网 | 原房主继续指挥。先交货，开放时旧任务、施工权限、模型连接和交货记录会清空。仍在线的伙伴重新待命 |
| 局域网访客 | 可以看到伙伴，不能指挥或改设置。访客与伙伴昵称冲突时，等受影响伙伴下线，由原房主改名后召回 |
| [独立服](../ops/install.md) | 服主安装并管理绑定、创建权限、施工区和模型。获准玩家可指挥自己的伙伴。客户端按服务器要求选装，同版面板可用时可查看和急停 |
| 仅来访客户端安装 | 服务器未装 MineBot 时，来访者无法靠本机模组生成伙伴或启用本地模型面板 |

## 安装与撤回

1. 在启动器内确认所选 Fabric 实例的完整游戏版本和游戏目录。核对[版本表](fabric-versions.md)和[各版依赖](../../gradle/targets/)。例如 [26.4 的依赖](../../gradle/targets/26.4.properties) 为 Java 25、Fabric Loader 0.20.1、Fabric API `0.169.4+26.4`、Carpet `26.4.1+v261219`。从 [v0.6.0-rc.1 预发布版](https://github.com/tyuubfjkn/MineBot/releases/tag/v0.6.0-rc.1) 的六个 Fabric JAR 中选对应的一份，下载 `SHA256SUMS.txt`，按[核验方法](fabric-versions.md#我该选哪个包)对照文件名与摘要。
2. 正常保存并退出游戏。升级前将同一时点的完整世界目录、配置、依赖和旧模组备份到实例外，记下原文件名与校验值，保留世界目录原名。世界备份要包含玩家数据、`minebot` 目录及根目录下已有的 `minebot-context-local.json`。
3. 在该实例 `mods` 里放入匹配版本的 Fabric API、Carpet 和 MineBot，各保留一份。旧 MineBot 移到 `mods` 外保管。单人玩家无需 Linux 管理工具。用新世界先走一遍上面的跟随、状态和急停步骤。
4. 若要退回 0.5.0，正常退出，另存最新世界，再在空目录[恢复升级前同一时点的完整备份](../ops/rollback.md)。保留最新模型用量。请勿用 0.5.0 打开 0.6.0 写入过的原档。单独更换 JAR 无法撤销方块、物品或重生锚充能的变化。

## 遇到问题

| 情况 | 下一步 |
| --- | --- |
| 存档记忆不可用 | 本次改动可能只留在内存，清空也可能未写入磁盘。正常退出，备份完整世界，检查存储空间和世界目录读写权限。不要直接覆盖原记录 |
| 输入指令没有响应 | 检查当前实例和世界是否已装对应版本，确认是原房主且仍存活，检查是否处于极限模式旁观状态。正在准备时稍后再查 |
| 已登记但没出现 | `/minebot bot status` 查在线、离线和冻结状态。登记成功只说明身份已保存。确认名额后，按**当前昵称**召回，别再 `create` |
| `Limit not saved` 或 `Registration limit unchanged` | 原上限仍有效，降额时已下线的伙伴不会自动回来。检查世界存储空间和文件占用，用 `/minebot bot status` 核对可用名额，再按当前昵称手动召回，例如 `/minebot bot join Nova`。反复失败时保留完整备份，不要手动删除临时文件 |
| `No safe ground nearby` 或落点被占 | 首次召唤时从树冠或陡坡移到平地，给伙伴留出上方两格空间。重登时到原下线处加载区块，移开占位者，再用 `/minebot bot join MineBot`，将 MineBot 换成当前名字 |
| `identity conflict` 或重名 | 先查名单和冲突玩家。若是局域网访客重名，等伙伴离线后由原房主改名。若是原主人、世界或绑定记录不符，保留备份核验，不要换 UUID |
| 跟随中没有追上 | 查当前维度和状态。伙伴不会跨维度追赶。到同一维度，在安全平地留出空位，确认仍在跟随。待命和急停后需重新下令 |
| 等待复活 | 普通生存先等主人重生、存档核验和安全落点。要取消自动上线用 `/minebot bot leave Atlas`，换成当前名字。`stop` 只停止动作，极限死亡无法复活 |
| `Cannot verify saved data` 或存档反复报错 | 正常退出，保留完整副本，核对原账号、世界目录和版本。不要单删玩家数据、`minebot` 或 `*.state` |
