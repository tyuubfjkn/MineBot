# 在隔离测试服停用和回退 MineBot

先确定目的。只想关闭模型时，按第 1 步让伙伴下线并停服，把 `config/minebot/policy.json` 的 `enableAI` 改成 `false`，保留其他字段，重启测试服。只想停工时，清空 `allowedRegions`，重启后所有伙伴都不能再在这个世界施工。两种操作都无需卸载模组或更改系统密钥。

**移走模组会保留已经挖掉的矿、放下的方块和物品去向。** 如需回到旧时间点，另见最后一节。以下只操作[这次新建的测试服](install.md)。

## 1. 停止接单，正常保存

1. 进入维护时段，保持白名单和回环监听。让所有测试者停止派发新任务，不再让其他人进入。先记录背包、经验、伙伴位置、关键方块和此次安装改过的文件。
2. 如有待交付的矿物，安全时先按[交货说明](../testing/delivery.md)收尾，核对实际拾取量。若有危险就立即急停。`Tossed` 只能证明已抛出，结果不明时先查地面和双方背包。离线后不能靠再次输入 `deliver` 恢复这次交付记录。
3. **每个主人**都在游戏里依次输入 `/ai all {stop}` 和 `/ai all {leave}`。`all` 只管该玩家有权控制的伙伴。按当前昵称逐个查 `/ai MB-Scout {status}`，核对已离线，再让真人退出。
4. 在**服务端控制台**依次输入 `list`、`save-all flush`、`stop`。等到保存完成和 Java 进程正常退出。若进程异常中止，先保留现场，不要直接重新召唤。

## 2. 核对每名伙伴的存档

示例世界目录为 `world`。请使用实际目录名。对本次上线过的每名伙伴，在 `bots.json` 找到其 `body`，它与主人的 `owner` 和内部编号 `id` 不同。用它找到下列两份文件。

[兼容表](../testing/fabric-versions.md)中的 26.x 版本使用 `world/players/data/<body>.dat`，1.21.11 使用 `world/playerdata/<body>.dat`。只检查对应目录。文件缺失时保留现场，不要从其他版本的存档里补文件。

| 文件 | 核对内容 |
| --- | --- |
| `world/minebot/<body>.state` | 文本记录的世界目录名、`id`、`body`、`owner`、登记名都与配置一致。存活并正常离线应为 `LEFT`，已死亡则为 `DEAD`。最后一段是 SHA-256 |
| 上述对应版本的 `.dat` 文件 | 这是原版保存的角色数据，包含背包。计算整个文件的 SHA-256，将计算结果转成小写，与记录的最后一段逐字比对。保留记录原样 |

在测试服目录用 **Windows PowerShell** 可以做只读比对。先填入伙伴 `body`。1.21.11 要把 `$playerDir` 改为 `playerdata`，世界目录不同也要相应替换。下面整段一起运行。`True` 只表示状态行末尾的 `LEFT` 或 `DEAD` 与文件摘要格式正确且摘要相符。还要单独核对身份和死亡情况。游戏在重登时会进一步检查存档内容和退出标记。

```powershell
& {
    $body = '换成伙伴的 body UUID'
    $playerDir = 'players/data'
    $record = Get-Content -Raw -LiteralPath "world/minebot/$body.state" -ErrorAction Stop
    $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath "world/$playerDir/$body.dat" -ErrorAction Stop).Hash
    $record -cmatch " (LEFT|DEAD) $($hash.ToLowerInvariant())\z"
}
```

在 Linux 下先把 shell 变量 `body` 设成同一角色的 UUID。26.x 在测试服目录运行 `sha256sum "world/players/data/$body.dat"`，1.21.11 则运行 `sha256sum "world/playerdata/$body.dat"`。只在本地查看记录，不把完整档案、个人标识或日志公开。

**出现 `ACTIVE`、身份不符、状态未知、缺文件、损坏或摘要不匹配时，暂停回退。** 保留这一份世界和配置，按[重登与死亡说明](../testing/rejoin.md)排查。不要改状态、删除角色、套用 `.dat_old` 或更换 UUID 绕过核验。`DEAD` 保留死亡结果，重新上线仍需经过重生检查。

## 3. 保留副本，再移出本次新增的组件

在停服状态下，把以下内容备份到测试服和源码目录之外的受限位置。保留安装前的副本，另存这一份停服后的完整副本，记录日期与版本。

- 整个世界目录，保留原目录名、区块、玩家数据、统计、进度和 `world/minebot` 下的所有文件，包括 `profiles.json` 和每个 `.state`。看到 `profiles.lock` 文件是正常的。
- `config/minebot` 下的绑定、策略和外观文件，服务配置、白名单及原模组清单。另存 `minebot-data/usage.json`（若存在），避免重启或迁移时丢失模型用量。
- 如用过 Linux 设置工具，由管理员在独立受限位置成对保管 `/etc/minebot/provider.json` 和 `/etc/minebot/api-key`，保留属主、所属组和权限。多个实例可能共用这对文件。此次停用无需更改它们或卸载工具。日后若恢复这对文件，重启前先[核对权限和硬链接数](setup.md#核对默认配置的权限)。

按安装清单将实际安装的 MineBot JAR 从测试服的 `mods` 移到单独的保留目录，例如 `minebot-0.2.0+mc26.4-fabric.jar`。对照安装前的清单恢复本次改过的配置。其他模组仍需的 Fabric API、Carpet 等共用依赖要保留。只有本次新增且确认无人使用的组件才可一起移出。**若仍保留 Carpet，MineBot 的命令保护已随模组移除。不要对伙伴的保留名或 UUID 使用 `/player`。**

## 4. 重启，验证结果

1. 用原启动器、原世界目录名、相同正版验证和白名单设置重启。检查日志中未加载 MineBot。控制台的 `help ai` 应找不到本模组的命令。
2. A 进入同一世界，核对背包、经验、位置和选定区块。确认没有自动出现的伙伴。正常保存停服，再核对伙伴的记录和原版文件摘要与卸载前一致。
3. 如需试装回来，在停服时恢复同版 JAR、依赖及同一套绑定，保持模型关闭。启动后用当前昵称先查 `status`，再 `join`。对照原位置、生命和物品，确认没有自动重放任务。死亡角色单独验证重生规则。

## 需要恢复旧世界时

只在另一个隔离目录中演练，从同一时间点的完整副本恢复世界和配套身份配置，保持世界目录末级名称和版本。不要覆盖现有数据或把旧背包拼进新世界。保留最新用量记录，关闭模型，避免恢复操作重置当天配额。核对玩家、伙伴、物品和区块后，再决定下一步。将卸载重启、重装和完整备份恢复的实测结果分别记入[发布检查表](release-checklist.md)。
