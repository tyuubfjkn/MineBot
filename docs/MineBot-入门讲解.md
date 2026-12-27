# MineBot 入门讲解 · 让队友听懂指令，自己把事情做完

[查看开发计划与三场试玩](superpowers/plans/2026-12-25-minebot.md)

[头顶状态和求助示例](survival-status.md) · 所有伙伴都先保护玩家，再听从授权指令，最后保护自己。状态、求助和危险判断由服务器本地处理。

[英文指令速查](commands.md) · [详细设计](minebot-v0.3.md) · [GitHub 源码调研](2026-12-25-minebot-github-research.md)

先按[兼容表](testing/fabric-versions.md)选择与游戏版本完全匹配的 Fabric 包。自己玩时，按[单人生存指南](testing/singleplayer.md)装到自己的游戏里。新建生存世界，在主世界找块空地，按 `Esc` → MineBot →「召唤」，或按 `T` 输入 `/ai MineBot {join}`。采矿和搭桥前在面板的「工作区域」里预览并确认范围。固定口令全程无需模型。

下面以[独立测试服](testing/first-join.md)为例。请服主先绑定角色、准备安全营地，施工前再[划定施工区](testing/work-zone.md)。

## 1. 进服后是什么体验

你和朋友进入同一个测试世界。假设伙伴登记的游戏名是 MB-Scout。你在聊天框输入 `/ai MB-Scout {join}`，一名由服务器控制的玩家加入世界。它有自己的位置、背包、工具和血量。第一次在约定好的营地见面。可以沿用这个名字，也可以输入 `/ai MB-Scout {rename MineBot}`。后面示例都用 MineBot。改名改变称呼，内部角色编号和背包不变。

你输入 `/ai MineBot {follow}`，它跟在身后。你走过一个拐角，它会尝试从拐角绕过来。你停下来，它给你留出走动的空间。走不过去时，它会说卡在哪里，不会为追上你把房子拆掉。你和朋友正常聊天，它不接任务。

到了矿洞，先给它一把适合挖铁的镐，指着铁矿输入 `/ai MineBot {mine iron 3}`。等它报告挖到的数量，再输入 `/ai MineBot {return}`，等它走近后输入 `/ai MineBot {deliver}`。记得自己走到掉落物上拾取。

模型默认关闭。**试连、发送任务请求和自动补试都可能收费。** 当服主[配置好模型并授权你使用](api-key.md)后，可以试试[一句话采矿、返回和交货](testing/english.md)。这条组合指令要求发令时能看到至少三块相邻的铁矿，彼此以方块的面连接，且都在[允许施工的区域](testing/work-zone.md)内。刚用固定口令采完，就换一处矿脉，走到够得着的地方，对准中间一块。

```text
/ai MineBot {Mine three blocks from this iron vein, then come back and give me the drops.}
```

收到 `Request pending` 表明伙伴在等待解析。它开始挖矿后，你可以用 `/ai MineBot {status}` 私下查看进展。收到交货提示后，再看自己的背包里有没有增加粗铁。

这里假设道路畅通、物品能辨认、附近没有其他人抢捡。实际数量按背包和掉落物核算。挖了三块矿、捡到几个物品、你最后捡到几个是三件事。结果不确定时不能多丢一次。

比如你请它挖三块铁矿。它刚挖掉第一块，朋友就站到了下一块矿上。伙伴停手，私下告诉你 `Mined 1 of 3. Collected 0 items.`。这时脚边有一份粗铁，背包里还没多出东西。别急着让它交货。先等人离开，再去安全的地方捡起掉落物。已取消的任务需要你[重新指向目标下令](testing/mining.md#停下来时怎么处理)。

## 2. 这些东西分别放在哪里

| 位置 | 装什么 | 用上面那句话来理解 |
| --- | --- | --- |
| 运行世界的一端 | 单人和局域网装在房主的游戏里，独立服装在服务器上。安装 Fabric Loader、Fabric API、Carpet 和 MineBot | 服务器知道谁发令、准星指向哪块矿、哪里能走，也负责让角色转身、挥镐、捡物品 |
| 来访玩家的电脑 | 服务器允许时，用同版原版客户端即可。选装 MineBot 也要配齐对应的 Fabric 依赖 | 客户端就是你打开来玩的游戏。它显示世界和角色，把你输入的指令交给服务器 |
| 可选的模型服务 | 一个模型 API，由 MineBot 调用 | API 可以理解成程序请模型回答问题的入口。它把你说的话整理成有限的几步，随后由服务器执行 |

主人离线后伙伴也会退出。自己玩无需另开机器人程序或安装服主管理工具。开放到局域网时，旧任务、施工授权和模型连接失效。只有本机原房主能重新下令。加入支持面板的独立服时，装了 MineBot 的玩家可以按 `Esc` 打开面板，指挥自己绑定的伙伴。只在来访者的电脑上安装，无法在没装 MineBot 的服务器里创建伙伴。

## 3. 一句话如何变成能执行的动作

1. **先记下你指的是什么。** 收到消息时立刻记住原矿格和发令玩家的固定身份编号。等模型回复时，你已经扭头看别处也没关系。名字可以改，身份不跟着改。
2. **检查能否直接执行。** `/ai MineBot {follow}`、`/ai MineBot {wait}`、`/ai MineBot {stop}`、`/ai MineBot {status}` 等完整口令由服务器直接处理。`Don't mine` 不能因为含有 `mine` 就开始工作。复杂说法才请求模型。
3. **只发送理解这句话所需的内容。** 模型会收到动作说明、临时角色编号和这条英文请求。服务器自己保管目标方块和权限。预期答复是「采指定的三块铁矿 → 回到发令者身边 → 交付本次收益」。只接受获准的动作和数量。你输入的正文会交给模型，别在里面写密码、密钥或其他私人信息。
4. **每一步由服务器检查。** 服务器判断能不能到达、是否有合适的工具、矿格是否仍然存在、有无其他人挡在面前。它走到能挖的位置，瞄准、挖、收集、核对结果，再做下一步。真正改变方块前要再查一次。
5. **完成或求助。** 缺镐时伙伴会私聊向你要镐。给它镐后用 `/ai MineBot {resume}` 继续剩余步骤。若目标被挖走或任务已取消，则需重新发令。成功后原地待命。

`this iron vein` 固定在发令时选中的地方，`come back to me` 一直指向你这个人。服务器在回程时再读你的位置。只能在已加载的安全区域内找路。走得太远、跨维度或遇到无法通过的地形，伙伴可能会停下并报告。

## 4. 模型想了 8 秒，这期间世界已经变了怎么办

以下是同一条指令可能遇到的不同情况。8 秒仅用于举例，没给推理设两秒截止时间。

[26.4 隔离服的 16 趟实测](testing/acceptance.md#从发令到实收)里，服务器确认收到指令的中位用时是 16 毫秒。能开工的 12 趟里，从模拟模型回复到伙伴第一次动作的中位用时约 57 毫秒。故意把回复延迟 55 秒的那一趟，主人在下令约 64 秒后捡到粗铁。真实 API 要等多久，取决于服务商和网络。

| 当时发生的事 | 服务器该怎么做 | 环境额外触发的模型请求 |
| --- | --- | --- |
| 你转头看向金矿 | 保留原铁矿，绝不把金矿当成新目标 | 0 |
| 你走到洞口 | 回程时找你现在的位置。你离开维度或下线则取消 | 0 |
| 远处刷出几只僵尸 | 没有影响脚下、路线或目标，继续 | 0 |
| 怪物挡在路上 | 有安全的路就绕，没路就报告。不会因刷怪擅自开战 | 0 |
| 队友从准星前跑过 | 立即停止挖掘，避免误伤。停止施工后等你重新下令 | 0 |
| 伙伴被攻击 | 停止危险动作并求助。允许时只移动到相邻安全处，不自动反击。仍可能受伤或死亡 | 0 |
| 你输入 `/ai MineBot {stop}` | 清空动作，作废正在等待的请求。8 秒后模型即使给出正确步骤也不能开工 | 0 |

**为什么不需要发几百条消息给模型？** 你说的是要完成什么事，换一条路通常不会改变这件事。服务器每次只查影响下一步的少量信息。路上多了堵墙就换路，离得很远的墙变了就忽略。移动中的玩家只保留最新位置。受击、急停和目标被挖走等重要信息会记录下来，不能被下一次普通移动覆盖。

[独立测试服对照](testing/acceptance.md#从发令到实收)里，同一句英文采铁指令分别在安静环境和附近生成 40 只僵尸的环境跑了一遍。两次都只访问模拟模型一次，请求体各占 740 字节，摘要相同。这只是这句话和测试配置的大小，换成别的话或模型会变。两次主人都捡到 3 份粗铁。

**为什么不让它一直动？** 假如它本来就在跟随，等待回复时可以继续跟。假如它原本正在拆东西，新行动请求到来先停手，避免你已经改主意，它还在拆。原本待命的角色得等模型弄明白再开始。你可以随时用 `/ai MineBot {status}` 查看进度。

**如果 API 真断了呢？** 固定口令和已经获准的步骤仍能在服内运行。尚未解析的新指令会显示等待或故障原因。网络故障与正常慢回复分开处理。即使请求重发，重复回复也只认一次。没有任何模型能保证永远在线。

## 5. GitHub 上具体借用什么

只想理解玩法，读到这里就够了。想看看出处，可以从下面几个例子入手。

| 来源 | 已有做法 | MineBot 怎么用 |
| --- | --- | --- |
| [Fabric API 的命令入口](https://github.com/FabricMC/fabric-api/blob/0.169.4%2B26.4/fabric-command-api-v2/src/main/java/net/fabricmc/fabric/api/command/v2/CommandRegistrationCallback.java#L32-L50)和 [Mojang 的 Brigadier](https://github.com/Mojang/brigadier/blob/master/README.md#L65-L101) | 给 Minecraft 注册命令，区分固定词和数字参数 | 直接利用现有命令系统接收 `/ai`。英文说法、停止优先和权限由我们处理 |
| [Carpet 的动作实现](https://github.com/gnembon/fabric-carpet/blob/v26.4.1/src/main/java/carpet/helpers/EntityPlayerActionPack.java#L137-L205) | 控制前进、瞄准、停止等玩家动作 | 作为控制身体的首选。还要自己教它选路、识别物品、避开人和核对结果 |
| [Mineflayer 跟随目标](https://github.com/PrismarineJS/mineflayer-pathfinder/blob/master/lib/goals.js#L332-L367)和[附近方块变化处理](https://github.com/PrismarineJS/mineflayer-pathfinder/blob/master/index.js#L408-L450) | 目标移动超过范围时更新路线，沿途方块变化才考虑重新规划 | 借鉴判断逻辑。你在原地小幅移动不需要反复计算整条路 |
| [Baritone 走路时的检查](https://github.com/cabaletta/baritone/blob/v1.20.0/src/main/java/baritone/pathing/path/PathExecutor.java#L196-L216) | 在行进中检查眼前和接下来几步是否仍可走 | 借鉴执行前检查。所查版本[使用客户端类](https://github.com/cabaletta/baritone/blob/v1.20.0/src/api/java/baritone/api/utils/IPlayerContext.java#L20-L25)，不直接塞进专用服务器 |
| [Mindcraft 的任务中断](https://github.com/mindcraft-bots/mindcraft/blob/develop/src/agent/modes.js#L596-L625) | 判断某种行为能否打断眼下的动作 | 只借鉴打断顺序。玩家喊停永远优先，默认不打开自动打怪和自主采集 |
| [Fabric GameTest](https://github.com/FabricMC/fabric-api/blob/0.169.4%2B26.4/fabric-gametest-api-v1/src/main/java/net/fabricmc/fabric/api/gametest/v1/GameTest.java#L27-L42) | 把游戏场景写成能重复运行的测试 | 把「路径中途堵住」「矿被挖走」做成可重复测试，再用两名真实玩家验证显示、误伤与操作手感 |

**以 Minecraft 26.4 为例。** [Carpet 26.4.1+v261219](https://github.com/gnembon/fabric-carpet/releases/tag/v26.4.1) 和 [Fabric API 0.169.4+26.4](https://github.com/FabricMC/fabric-api/releases/tag/0.169.4%2B26.4) 已和 MineBot 一起完成[隔离服验证](testing/dedicated.md)。其他游戏版本请查[兼容表](testing/fabric-versions.md)和[各版依赖锁](../gradle/targets/)。[Carpet 创建假人的代码](https://github.com/gnembon/fabric-carpet/blob/v26.4.1/src/main/java/carpet/patches/EntityPlayerMPFake.java#L103-L114)会设置位置和生命值，MineBot 会另行检查[重登时的角色状态](testing/rejoin.md)。其余研究项目只用于参考，不用另行安装。

## 6. 两个伙伴怎样共享一个模型

你说 `/ai MineBot,Nova {MineBot, mine the iron block I'm pointing at. Nova, follow me.}`。两个名字都在你的控制范围内时，一次解析就可以拆出两份任务。MineBot 只拿到这块矿的授权，Nova 只拿到跟随授权。两人能共享附近地形，但各有自己的工具、路线和任务进度。你输入 `/ai MineBot {stop}`，Nova 仍然跟着你。`/ai all {stop}` 可以停止你有权控制的全部伙伴。

想让两人分工采三块矿，可以直接输入 `/ai MineBot,Nova {mine iron 3}`。在可采矿石足够时，第一位负责两块，第二位负责一块。[分工与让路实测](testing/reservations.md)覆盖了两人想挖同一块矿、狭窄洞口相遇、等工具和单独停手。两人共用一个模型入口，空闲时没有后台对话。

## 7. 第一次试玩怎样才算成功

先用独立测试世界，保留正版验证和白名单，不拿现有存档冒险。下面按顺序验证。任何一步失败都能知道是哪里出了问题。

1. **看得见。** 你和朋友能看见同一个伙伴。只有你能指挥它。残血下线再回来没有凭空回血，背包不复制，改名后还是原来那个伙伴。
2. **跟得上，喊得停。** 不接模型，先跑一段有拐角、窄门、台阶和死路的路线。中途放一堵墙，看它绕路或报告。它不能拆墙、瞬移或自行搭桥。
3. **能干完活。** 固定口令指定三块矿，核对消耗、拾取和交付。另测队友从面前经过、工具不足和目标被挖走。再试用三块自带圆石搭短桥，确认前不能消耗。
4. **模型慢也能用。** 用模拟回复分别等 3、8、20 秒，没改口时正确执行一次，喊停后绝不执行。持续刷怪和移动不应增加推理请求。如果你决定接入真实 API，先确认费用和用量上限，再用同一批英文请求统计完成率、误操作和实际等待时间。
5. **第二名伙伴再加入。** 确认两人不会抢同一块矿，一人卡住不影响另一人，单独停止和全部停止都能生效。

最有说服力的第一场演示是关掉模型服务，先让伙伴跟你进矿、避开新障碍、把指定矿物带回来。想试模型时，再用上面的英文例句完成同一件事。
