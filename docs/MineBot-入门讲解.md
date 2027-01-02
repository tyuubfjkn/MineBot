# MineBot 0.6.0 入门讲解

第一次玩，先试着让伙伴跟你走、停下来，再带一块铁矿回来。全程可以关闭模型。需要的模组和版本见[单人安装步骤](testing/singleplayer.md#安装与撤回)。运行世界的一端要安装 MineBot，单机和局域网由原房主操作，独立服由服主[设置角色和权限](ops/install.md)。

从 0.5.0 升级时先退出并备份完整世界、配置和旧模组。继续使用 `/minebot` 分组指令。旧 `/ai` 已移除，没有兼容入口。验证范围见 [0.6.0 上下文记录](testing/context-0.6.md)和[上一版交互测试](testing/interaction-0.5.md)。

## 叫一位伙伴跟你走

在自己的单人生存世界找块空地，按 `T` 逐条输入。第一条会在空名单中登记 MineBot。等它出现，再给它改名。如已登记过，先用 `/minebot bot status` 看名单，按当前名字召回。首次没有安全位置就换到平地重试，不必再创建。

```text
/minebot bot join MineBot
/minebot bot rename MineBot Atlas
/minebot command follow Atlas
```

沿平地走几步，观察 Atlas 跟随。输入 `/minebot bot status Atlas` 看生命、饥饿、当前维度和任务。然后用 **`/minebot command stop Atlas`** 停手。下次下令仍叫 Atlas。正常下线用 `/minebot bot leave Atlas`，召回用 `/minebot bot join Atlas`。

按 `Esc` 打开 MineBot 可以查看伙伴、阅读帮助和全部急停。想看有哪些指令，在聊天里输入 `/minebot ` 后按 Tab。先选分组，再选操作和名字。空名单也能用 `/minebot help` 看全部用法，或用 `/minebot help command` 查固定动作。紧急时直接输入 `/minebot stop all`。

**持续跟随只在主人处于生存模式时可用。** 切到创造、冒险或普通旁观模式仍能指挥，但持续跟随会停止。切回生存后重新下令。极限模式的旁观者无法指挥。

## 如果你在路上死亡

用固定指令跟随时，你在同一连接里以生存模式重生，活着的 Atlas 通过安全检查后可接着跟，无需再召唤。近处走路，落后时可在安全直路上冲刺，同维度相距至少 12 格才尝试安全传送。待命和急停仍有效。你在死亡画面时它也会受伤，普通受击不会引发全队重复提醒。原来的施工和交货已取消，重生后要重新下令，施工还需重新授权。

如果 Atlas 自己死亡，普通生存会自动尝试在你的有效出生点复活，回来后待命。想再一起走，用 `/minebot command follow Atlas`。[查看复活条件和等待原因](survival-status.md#伙伴死亡后)

## 让 Atlas 带一块铁矿回来

1. 找一块露出的铁矿石。给 Atlas 一把耐久充足的石镐，确保它捡到并有空位。让出矿块和通路。
2. 在矿脉附近输入 `/minebot config work preview`，核对维度、范围和伙伴名单。确认后发 `/minebot config work confirm`，授权 10 分钟。
3. 靠近到自己能挖的地方，对准矿块，发送 `/minebot command mine Atlas iron 1`。等它报告挖掉和捡到的数量。若提示缺镐，补齐后等 `Ready` 再发 `/minebot command resume Atlas`。
4. 输入 `/minebot command return Atlas`，等它走到你 3.5 格以内。确保前方无人挡路，再用 `/minebot command deliver Atlas`，走过去捡起物品，检查背包。
5. 用 `/minebot config work off` 关闭施工区。自己捡起的数量、伙伴收集的数量和挖掉的矿块数可能不同。看到 `Tossed` 表示伙伴已经抛出物品。

如果有人踩上矿块，伙伴可能停工。用 `/minebot bot status Atlas` 查看已经完成多少。等人走开，只对尚未完成的部分重新下令。更多操作见[采铁、交货与手动搭桥](testing/singleplayer.md#采铁交货和搭桥)。

## 再叫一位伙伴

每个世界每位主人默认有 **1 个登记名额**。离线和死亡都会保留登记。假设原房主的游戏名是 Alex，把 Alex 换成自己的玩家名。等第一条保存成功再执行第二条。

```text
/minebot admin limit Alex 2
/minebot bot create Nova
```

等两位都上线，用 `/minebot command follow Atlas,Nova` 一起走。`/minebot command stop Nova` 只叫停 Nova，`/minebot stop all` 叫停自己的全队。缩减上限时，较晚登记的伙伴先冻结。调回上限后用 `join` 叫回。极限模式里死亡的伙伴不能复活。

## 想用一句话交代任务时

先看[模型设置与费用](api-key.md)。本机原房主用 `/minebot config model setup` 打开设置窗，只在窗口填写地址和密钥。当前会话只改模型时，保持地址和密钥框不动即可复用当前密钥。独立服用服主提供的连接和额度。**需要模型处理的 `talk` 正文、同组近期对话、偏好和任务进度等可能发给服务商。一条委托可能产生多次收费请求，较长的历史可能增加输入费用。**

例如，重新授权后对准三块可见、相连且够得着的铁矿，发送这条委托。

```text
/minebot talk Atlas Mine 3 iron ore and bring me the drops.
```

模型可以回答、追问或安排接下来的步骤。游戏会记住发令时指向的目标，根据实际进度和现场变化继续提供摘要。转头不会让原来的请求改挖另一处。一次只交代一种施工，明确写出数量。采铁上限 8 块，圆石直桥上限 5 格，未指定数量时默认最多 1 块或 1 格。

想告诉伙伴你的习惯，可以说 `/minebot talk Atlas 请记住，挖铁时优先安全`。这句话只表达偏好，不会让 Atlas 开始挖矿。收到回复后，用 `/minebot context show Atlas` 看最近记录，再用 `/minebot context status Atlas` 核对容量和存档状态。后两条查询不消耗模型额度。

识别为提问时，Atlas 暂停动作，原任务仍有效且安全时可继续。带请求语气的问句可能被当成委托。只想查看状态时直接用 `/minebot bot status`。**AI 搭桥可以在授权范围内通过现场检查后直接开工**。需要先看桥梁预览时，改用手动 `/minebot command bridge Atlas 3`，核对后再单独输入 `/minebot command confirm Atlas`。

等回复时也能急停。`/minebot talk Atlas Stop` 整句叫停在线的 Atlas，无需模型，已停的任务不能恢复。已经发出的请求仍可能收费，迟到的回复不能让已停止的任务重新开工。伙伴只会使用已实现的技能，不能自动穿越传送门、自由建造整栋房屋或主动战斗。

## 下次还记得什么

在 Atlas 空闲时，试试 `/minebot talk Atlas 记住我喜欢石砖`。这次对话可能收费。等它回答后，用 `/minebot context show Atlas` 看近期摘要和对话。用 `/minebot context status Atlas` 查估算用量，默认上限为 64K。所有 `context` 操作都不调用模型。

退出世界后，近期原话和话题摘录清除。通过过滤的明确偏好、最近任务摘要、游戏核实的进度和容量设置可随世界保存。下次回到同一世界，叫回 Atlas 并启用同一接口，就可以接着问。它不会凭记忆重新开工。

Atlas 的单独对话与 Atlas、Nova 的双人对话分开。用 `/minebot context clear Atlas` 会清除单独会话在所有接口的记录和设置，取消对应的 AI 任务。双人会话保留。[调容量、整理或清除团队记录](commands.md#管理上下文)

[指令速查](commands.md) · [换肤和改名](appearance.md) · [状态、补给和复活](survival-status.md) · [单人和局域网指南](testing/singleplayer.md)
