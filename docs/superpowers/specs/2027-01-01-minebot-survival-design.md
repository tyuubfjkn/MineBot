# MineBot 生存与指令改进书

审阅稿　2027 年 1 月 1 日　　试玩版本 0.3.0　　Minecraft 26.4 Fabric

建议先修正死亡处理，再验收提示、名字和指令。最重要的测试是重走本次试玩路线。主人在伙伴跟随时被骷髅射杀，点击重生后就能继续同行。全程不用再输 join。

## 试玩中发生了什么

| 本机时间 | 已核对的记录 | 说明 |
| --- | --- | --- |
| 05:57:14 | 登记成功，第一次召唤失败 | 登记和实际进场是两步。提示没有说明本次具体卡在哪里。 |
| 05:59:22 至 05:59:41 | 系统用 MB-… 宣告加入，随后确认跟随 | 玩家下令用的是 MineBot。游戏里已经出现两套名字。 |
| 06:00:56 至 06:01:14 | 18 秒内收到 5 条相同警告 | 受到伤害后，模组却告知玩家即将受伤。 |
| 06:01:17 至 06:01:33 | 主人被骷髅射杀，同秒伙伴退出，16 秒后仍提示离线 | 这次有主人死亡和伙伴下线的记录，没有伙伴自身死亡的证据。 |

依据为 26.4-Fabric 客户端 latest.log 第 206–243 行和 [0.3.0 源码](https://github.com/tyuubfjkn/MineBot/tree/4a30d86727c45bdc654ce59a5df6c0ff97c2320c)。本文省略账号和完整编号。本轮只做调查和设计。

## 为什么上次验收通过了

[旧客户端测试](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/clienttest/java/dev/minebot/preview/PreviewProbe.java#L723-L735)要求主人死亡时伙伴消失，主人重生后仍须离线，再替玩家发一次 join。我上次把这条测试算作通过，漏掉了你期望的自动归队。

## 你可以按这三条审阅

**宠物式跟随。** 按你选定的规则，平时跟随和主人重生后都能安全追上。待命和急停始终有效。

**两种死亡分别处理。** 主人死亡时，活着的伙伴保留原身体。伙伴在普通生存中死亡后自动复活，极限模式下永久死亡。

**精简入口。** 自然语言走 talk，固定动作走 command。分组和兼容规则见第 4 节。

# 1　受伤后，谁应该收到什么提示

**为什么会提醒真人。** 代码能区分主人、伙伴和旁人。[受伤分发](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/main/java/dev/minebot/bot/SessionManager.java#L478-L487)会让每个在线伙伴判断这次伤害。[安全检查](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/main/java/dev/minebot/world/ActionGuard.java#L87-L111)把主人和附近可见真人也纳入提醒，找不到具体危险就用泛称。每个伙伴各记一份，普通受击只合并约半秒内的重复提醒。连续中箭很容易反复弹出同一句话。

[消息发送规则](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/main/java/dev/minebot/world/LocalSafety.java#L154-L173)还把真人受伤计入“玩家有危险”的状态。[旧保护测试](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/gametest/java/dev/minebot/PlayerProtectionTest.java#L154-L165)要求旁人扣血时通知双方。这与阻止误挖、提醒深井风险是两件事。

## 按受伤对象和实际危险分流

| 场景 | 玩家应看到的结果 | 伙伴应做的事 |
| --- | --- | --- |
| 主人摔伤、被射中或受击 | 不重复原版扣血反馈，不显示伙伴受伤 | 记录主人受击。独立复核危险，必要时暂停施工。单纯扣血不取消跟随意愿。 |
| 路过的真人或其他模组假人受伤 | 不向本人、主人或其他队伍群发伤害播报 | 不把他们记成自己的伙伴。保留挖放前对周围玩家的保护。 |
| Nova 自己受伤 | 主人收到“Nova 受伤，生命 14/20”，头顶同步 | 只更新受伤的伙伴。合并连续伤害，低血或死亡立即更新。 |
| 塌方、落刺或岩浆风险 | 受影响者收到具体预警。若停工，主人只收一次原因 | 先阻止危险动作，再发送提示。不等模型回复，也不自动反击玩家。 |

## 用同一段战斗验收

安排 1 位和 3 位伙伴各跑一次。主人按原时间间隔中箭 5 次，普通受击播报必须为 0，伙伴血量不变。依次让两位伙伴受击，名字和血量不能串。建议同一对象同一原因 3 秒内合并，危险升级立即通知。

深井预警以伙伴为中心。可见且受影响的玩家在 8 格处收到提醒，在范围外或被遮挡时不收到。边界测试用 8 格与 8.01 格。无论是否发消息，伙伴都必须拦截误挖。

# 2　平时跟得上，主人重生后能归队

**沿用原版狗的行为。** 狼的跟随逻辑要求对象是可驯服动物。MineBot 用的是玩家身体，建议保留它的背包、皮肤和操作能力，借用认主、跟随和坐下等待的规则。直接重建替身容易让物品重复结算。

## 你选定的跟随规则

| 时机 | 预期行为 |
| --- | --- |
| 平时跟随或主人重生后归队 | 仅持续跟随时生效。近处走路，相隔至少 12 格且同维度时，才尝试安全传送。原身份、装备和背包一起移动。 |
| 主人进入死亡画面 | 伙伴留在原地，仍会受伤，只做必要自保。清除施工、交货、旧路径、模型请求和施工授权。保留跟随意愿或明确的停留指令。 |
| 主人点重生 | 用同一世界、原主人身份、有效连接和当前权限识别新的玩家实体。原伙伴继续在线，背包和生命值不重置，不扣伙伴的重生锚充能。 |
| 待命、急停或施工 | 禁止自动传送。待命和急停保持原样。主人死亡会终止施工，重生后等新指令。极限主人转旁观时，建议保存伙伴并下线，旁观者无权指挥。 |
| 落脚受阻或异维度 | 不强开区块，不跨维度。只用主人附近地面稳固、头顶有空间且无人占用的安全位置。失败时报告原因，条件改变后再试。 |

传送前再次检查当前指令、危险和占位。多伙伴分开落地。乘骑、乘车或已急停时禁止传送。采矿、交货中的短途寻路不触发追赶。12 格是建议门槛，可按实测调整。

## 为什么改一处退出逻辑还不够

[死亡事件](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/main/java/dev/minebot/MineBot.java#L85-L103)会触发[房主清理](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/main/java/dev/minebot/LocalSessions.java#L221-L224)，[会话切换](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/main/java/dev/minebot/bot/SessionManager.java#L571-L597)还会直接让伙伴退出。会话记住的是原玩家对象，重生时该对象会被替换。[每刻检查](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/main/java/dev/minebot/bot/SessionManager.java#L731-L751)仍会清退失效会话。仅去掉一次退出调用无法解决问题。

建议分开记录“身体还在”“主人能否下令”“是否跟随”。主人死亡期间撤销执行权，复活后重新绑定。原连接真正断开、权限撤销、冻结或关服时继续安全保存下线。其他玩家、同名者和旧回调都不能接管。

参考本机 26.4 的 Wolf、FollowOwnerGoal 和 TamableAnimal。原版门槛为距离平方 144。具体寻路和落点排序留给开发时验证。

# 3　伙伴自己死亡时，自动回到主人出生点

**此项重新验收。** [死亡登记](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/main/java/dev/minebot/bot/SurvivalRestore.java#L144-L169)会核实当前受管身体，[复活队列](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/main/java/dev/minebot/bot/RespawnCoordinator.java#L153-L201)还要等主人有效、旧身体移除、存档核验和落脚条件。本次日志无法确定伙伴单独死亡时在哪一步受阻。下轮要分别实测伙伴死亡和双方同时死亡。

## 每种情况只允许一个结果

| 情况 | 应有结果 |
| --- | --- |
| 普通生存，只有伙伴死亡 | 死亡当刻登记一次。旧身体移除且存档核实后，第一个安全可用的游戏刻就尝试复活。无需 join、模型或人为倒计时。 |
| 主人有有效床或重生锚 | 读取主人最新有效出生点。可用的下界锚允许跨维度复活。成功一次只扣一格，失败重试不重复扣。 |
| 床被拆、锚耗尽或没有个人出生点 | 按游戏规则回世界出生点。临时区块未就绪或落脚被占时保留等待，不能把暂时受阻当成永久失效。 |
| 主人和伙伴同刻死亡 | 死亡先后各测一次。先完成真人重生，再以实际剩余充能和有效出生点处理伙伴。队列不能因主人换了身体而丢失。 |
| 多伙伴争最后一格充能 | 按死亡登记顺序串行核算。同一充能只给一位，下一位重查出生点。所有人各有且仅有一个身体。 |
| 极限世界、主动下线或冻结 | 极限死亡不可复活，改名或重启也不能绕过。明确 leave 或冻结阻止自动上线。stop 仅停动作，不取消正常复活。 |

## 怎么定位伙伴没回来的原因

在隔离世界为每次死亡编号，分别记录死亡、旧身体移除、存档核验、选点、放置和可接令的时刻。只有下线记录时先查离线原因，禁止直接补造一个新身体。

## 结算只做一次，等待时说明原因

每次死亡只保留一份记录。按死亡当时的保留物品规则结算背包和经验。成功放置且存档确认后标记已完成。遇到重启先核验身体和锚的充能记录，不能补发已掉落的物品。

普通重生成功后显示“Nova 已在你的床边复活，正在待命”。不恢复挖矿或交货。超过 1 秒要说清正在等主人、区块还是安全空位，状态变化时再提示。主人仍在死亡画面时暂存结果，重生后补发一次。

[落脚和占位检查](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/main/java/dev/minebot/carpet/CarpetBody.java#L222-L236)失败后，当前[重试间隔](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/main/java/dev/minebot/bot/RespawnCoordinator.java#L243-L263)最长可达 200 刻。建议在障碍消失、主人重生或区块就绪时提前唤醒，保留低频兜底。存档异常时明确暂停并保护原件，禁止靠新建空背包掩盖失败。

# 4　指令先分组，再选伙伴

当前[顶层操作表](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/main/java/dev/minebot/command/Order.java#L12-L19)有 22 项。建议按用途收为 6 个入口，普通玩家最多看到 5 个。Tab 只列此时有权使用的项目。先选功能，再指定名字、英文逗号名单或允许使用的 all。所有示例都是拟议的新写法。

| 入口 | 常用示例 | 分工 |
| --- | --- | --- |
| talk | /minebot talk Nova 附近安全吗？ | 对话或任务，由模型决定是否行动。 |
| command | /minebot command follow Nova | 固定动作直接执行，不让模型猜意图。 |
| bot | /minebot bot status Nova | 召唤、查看、改名、外观和下线。 |
| config | /minebot config model setup | 模型和施工区域设置。密钥只填在遮罩框内。 |
| admin | /minebot admin limit Alex 2 | 设置玩家名额，按权限显示。 |
| help | /minebot help command | 分组帮助。只显示可用项和示例。 |

## 旧操作如何归类

**command**　移动用 follow、wait、return、retreat。任务用 mine、deliver、bridge、confirm、resume。停止用 stop。

**bot**　create、join、leave、status、rename、resetname、skin。例如 /minebot bot rename MineBot Nova。

**config 与 admin**　model 和 work 下的各项参数保持不变。admin limit 保留 0–255、默认 1、离线计数、冻结与解冻规则。普通玩家查看自己名额用 bot status。

**新世界试用**　先输 /minebot bot join MineBot。看到上线回执后，再输 /minebot command follow MineBot。若伙伴叫 stop，就用 /minebot command follow stop。all 仍为保留字。

## 保留急停和旧习惯

保留 /minebot stop all 和 Esc 急停。建议原扁平写法至少兼容一个版本，隐藏旧补全，成功时仅首次提示新写法。旧 /ai 不得变成收费对话。错词只给示例。解析前保留[原始指令的一次性校验](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/main/java/dev/minebot/command/LocalOrder.java#L17-L28)。

固定跟随、查询和急停不调用模型。恢复已有 AI 任务可能继续计费，模型连接测试也会发请求。talk 可触发多步动作，始终受名额、施工授权和游戏端安全规则限制。

# 5　头顶只显示玩家取的名字

玩家把伙伴改名为 Nova 后，聊天指令、头顶、队伍名单和停工提示都应该叫 Nova。头顶示意如下，数值只用于说明排版。

**Nova**
生命 18/20　饥饿 16/20
正在跟随

## 编号为什么会跑出来

[本地登记](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/main/java/dev/minebot/bot/LocalRegistration.java#L203-L208)会生成以 MB- 开头的内部账号名。[玩家档案](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/main/java/dev/minebot/skin/ProfileTextures.java#L12-L19)用它创建游戏身份。[昵称查询](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/main/java/dev/minebot/bot/BotRegistry.java#L300-L305)另有一套规则，优先取改名后的称呼，否则用初始名。改昵称不会自动替换玩家实体的原生名牌。

[头顶状态](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/main/java/dev/minebot/display/OverheadStatus.java#L112-L118)另画生命、饥饿和动作。[旧画面检查](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/clienttest/java/dev/minebot/preview/PreviewProbe.java#L831-L844)只检查附近有没有这些文字，没核对标签属于谁。日志证实加入和退出消息出现了内部名。头顶具体渲染以你的反馈为依据，后续需要画面复核。

## 建议让所有显示位置共用同一个名字

| 位置 | 处理规则 |
| --- | --- |
| 头顶 | 用已保存昵称作为首行。仅对 MineBot 受管身体隐藏原生内部名，避免两层名字。远离、遮挡和隐身时继续遵守可见性限制。 |
| Tab、系统消息及面板 | 加入、离开、死亡、复活、求助和名单统一取显示名。不能把其他玩家或其他模组的消息一起替换。 |
| 身份、背包和皮肤 | 保留原有编号及绑定。改名保存成功后原地刷新，失败保留旧名。重生、重进、换肤和恢复初始名都不得串号。 |

## 先验证最容易出错的画面

建议优先用世界端控制原生名牌可见性，配合现有文字显示。先验证同名真人、已有计分板队伍和无客户端模组的访客。不得改变碰撞、友伤或队伍归属。若只能在装有模组的客户端隐藏编号，必须明示该限制，不能将多人显示判为通过。

两位伙伴并排站立，交替改名、受伤、死亡和重进，分别从正面、遮挡处和远处检查。近处每人只有一张对应名牌，屏幕上无旧名、内部编号、错位或幽灵标签。

# 6　复测与交付条件

**先复现，再改动。** 在隔离的 26.4 世界重走本次路线，先让旧版复现问题。把“重生后必须手动召回”改成“同一伙伴持续在线且能接令”。以下是计划，尚未执行。

| 顺序 | 需要再查的问题 | 通过条件 |
| --- | --- | --- |
| 01　首次召唤 | 树冠、斜坡、平地和被占位置。当前[初始选址](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/main/java/dev/minebot/world/WorldWatch.java#L70-L88)只查 4 格内、上下各 1 格。 | 分清已登记、找不到安全地面、身份冲突及读档失败。移到平地重试不重复占名额。 |
| 02　连续受击 | 单人、多伙伴、旁人和无关假人。打断跟随后再让主人死亡。 | 普通真人受伤不刷屏，必要的停工和施工预警保留。原跟随意愿不会被一次受击抹掉。 |
| 03　真人重生 | 跟随、待命、急停、施工各跑一次，交替测试死亡、换维度、真断线和访客加入。 | 未死伙伴不离线，复活后能指挥。迟到的模型回复无效。旧施工授权不能恢复。 |
| 04　宠物跟随 | 分别测 11.9 格和 12 格，再测跨维度、岩浆和多人抢位。平时及重生后各做一次。 | 近处只走路，远处可安全追上。无落点不强移。检查急停、待命和施工都不会传送。 |
| 05　伙伴复活 | 每版至少 20 次安全出生点实测，另外覆盖堵床、最后一格锚、同时死亡、重启和极限。 | 安全且已加载时至少 95% 在死亡后 1 秒内回归，全部自动完成。另记最长等待。保留背包开关各测一次，物品和经验不重复。 |
| 06　名字与指令 | 双伙伴并排，名字与操作同名，旧写法、错误参数、越权和模型关闭。 | 每次输入只执行一次，无效指令不发模型请求。两名观察者分别核对头顶、Tab 和系统消息。 |

## 额外发现与放行标准

[主人清理逻辑](https://github.com/tyuubfjkn/MineBot/blob/4a30d86727c45bdc654ce59a5df6c0ff97c2320c/src/main/java/dev/minebot/bot/SessionManager.java#L389-L397)还会关闭本机模型、撤销施工区。建议同一连接内暂停模型访问，重生后核验身份再恢复剩余额度，不重发旧请求。真正退出、换主或开放局域网仍清除密钥。施工区需重新授权。

先验证 26.4，再复测 26.4.1、26.3、26.2、26.1.2 和 1.21.11。单机、局域网房主、独立服和无模组访客分开记录。使用合成数据与本机临时服，禁止连接现役服或改原存档。画面、真实模型和未跑项目单列，不能用自动测试数量替代。
