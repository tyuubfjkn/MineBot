# MineBot 0.3.0 入门讲解

第一次玩，先试着让伙伴跟你走、停下来，再带一块铁矿回来。全程可以关闭模型。需要的模组和版本见[单人安装步骤](testing/singleplayer.md#安装与撤回)。运行世界的一端要安装 MineBot，单机和局域网由原房主操作，独立服由服主[设置角色和权限](ops/install.md)。

## 叫一位伙伴跟你走

在自己的单人生存世界找块空地，按 `T` 逐条输入。第一条会在空名单中登记 MineBot。等它出现，再给它改名。

```text
/minebot join MineBot
/minebot rename MineBot Atlas
/minebot follow Atlas
```

沿平地走几步，观察 Atlas 跟随。输入 `/minebot status Atlas` 看生命、饥饿、当前维度和任务。然后用 **`/minebot stop Atlas`** 停手。下次下令仍叫 Atlas。正常下线用 `/minebot leave Atlas`，召回用 `/minebot join Atlas`。

按 `Esc` 打开 MineBot 可以查看伙伴、阅读帮助和全部急停。想看有哪些指令，在聊天里输入 `/minebot ` 后按 Tab。先选操作，再写名字。

## 让 Atlas 带一块铁矿回来

1. 找一块露出的铁矿石。给 Atlas 一把耐久充足的石镐，确保它捡到并有空位。让出矿块和通路。
2. 在矿脉附近输入 `/minebot work preview`，核对维度、范围和伙伴名单。确认后发 `/minebot work confirm`，授权 10 分钟。
3. 靠近到自己能挖的地方，对准矿块，发送 `/minebot mine Atlas iron 1`。等它报告挖掉和捡到的数量。若提示缺镐，补齐后等 `Ready` 再发 `/minebot resume Atlas`。
4. 输入 `/minebot return Atlas`，等它走到你 3.5 格以内。确保前方无人挡路，再用 `/minebot deliver Atlas`，走过去捡起物品，检查背包。
5. 用 `/minebot work off` 关闭施工区。自己捡起的数量、伙伴收集的数量和挖掉的矿块数可能不同。看到 `Tossed` 表示伙伴已经抛出物品。

如果有人踩上矿块，伙伴可能停工。用 `/minebot status Atlas` 查看已经完成多少。等人走开，只对尚未完成的部分重新下令。更多操作见[采铁、交货与手动搭桥](testing/singleplayer.md#采铁交货和搭桥)。

## 再叫一位伙伴

每个世界每位主人默认有 **1 个登记名额**。离线和死亡都会保留登记。假设原房主的游戏名是 Alex，把 Alex 换成自己的玩家名。等第一条保存成功再执行第二条。

```text
/minebot limit Alex 2
/minebot create Nova
```

等两位都上线，用 `/minebot follow Atlas,Nova` 一起走。`/minebot stop Nova` 只叫停 Nova，`/minebot stop all` 叫停自己的全队。缩减上限时，较晚登记的伙伴先冻结。调回上限后用 `join` 叫回。普通死亡会尝试在主人的有效重生点复活，极限死亡无法复活。

## 想用一句话交代任务时

先看[模型设置与费用](api-key.md)。本机原房主用 `/minebot model setup` 打开设置窗，只在遮罩框输入密钥。独立服用服主提供的连接和额度。**`talk` 正文和现场摘要会发给服务商，一条委托可能产生多次收费请求。**

例如，重新授权后对准三块可见、相连且够得着的铁矿，发送这条委托。

```text
/minebot talk Atlas 挖三块铁矿，把捡到的矿物带给我。
```

模型可以回答、追问或安排接下来的步骤。游戏会记住发令时指向的目标，根据实际进度和现场变化继续提供摘要。转头不会让原来的请求改挖另一处。一次只交代一种施工，明确写出数量。采铁上限 8 块，圆石直桥上限 5 格，未指定数量时默认最多 1 块或 1 格。

模型可能误解问句。只想查看状态时直接用 `/minebot status`。**AI 搭桥可以在授权范围内通过现场检查后直接开工**。需要先看桥梁预览时，改用手动 `/minebot bridge Atlas 3`，核对后再单独输入 `/minebot confirm Atlas`。

等回复时也能急停。已经发出的请求仍可能收费，迟到的回复不能让已停止的任务重新开工。伙伴只会使用已实现的技能，不能自动穿越传送门、自由建造整栋房屋或主动战斗。

[指令速查](commands.md) · [换肤和改名](appearance.md) · [状态、补给和复活](survival-status.md) · [单人和局域网指南](testing/singleplayer.md)
