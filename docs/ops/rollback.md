# MineBot 0.3.0 候选版的迁移、停用与回退

只在[隔离测试服](install.md)或专门生成的测试世界副本中演练。**要回到 0.2.0，必须恢复升级前同一时间点的整套备份。** 新旧登记和死亡记录的格式不同。单独换回旧 JAR 无法撤销掉落、经验变化、物品转移、重生锚扣费或方块变化。

| 目的 | 操作 |
| --- | --- |
| 暂停本人任务 | `/minebot stop all`。还要下线或取消待复活时，再用 `/minebot leave all` |
| 停用某位玩家的全部伙伴 | 在独立服控制台直接输入 `minebot limit Alex 0`，把 Alex 换成玩家账号。等保存成功再复查。保留登记和背包 |
| 只关闭模型或施工区 | 独立服正常停服后将 `config/minebot/policy.json` 的 `enableAI` 改为 `false`，或清空 `allowedRegions` 禁止施工，保留其他字段后重启。无需更改系统密钥 |
| 卸载并保留当前世界进度 | 依次执行第 1–4 节，保留完整存档 |
| 回到旧版或指定时间点 | 先保留当前副本，再按最后一节在另一空目录恢复 |

## 1. 停止接单，正常保存

1. 保持白名单和回环监听。让所有测试者停止派发任务，不再让其他人进入。记录版本、伙伴名单、位置、背包、经验、关键方块和重生锚余量。
2. 若环境安全，先用 `/minebot deliver MB-Scout` 收尾并走近拾取，按实际昵称替换。若有危险就立即急停。`Tossed` 只能证明已抛出，结果不明时先查地面和双方背包。离线后无法恢复这次交付记录。
3. **每位主人**在游戏里依次输入 `/minebot stop all`、`/minebot leave all`、`/minebot status`，有多页时按提示翻页。`all` 只管本人伙伴。确认已经下线、没有待自动复活或待保存的伙伴后再让真人退出。控制台无法代替主人下令。
4. 在**服务端控制台**依次输入 `list`、`save-all flush`、`stop`。等保存完成、Java 进程正常退出。异常中止时先保留现场，暂停重召唤和覆盖操作。单人测试副本用保存并退出，等游戏完全关闭。

## 2. 检查伙伴的存档

示例世界目录为 `world`，请换成实际目录。独立服从 `world/minebot/membership.json` 逐个核对伙伴，静态绑定还要比对 `config/minebot/bots.json`。旧版独立服未迁移时查 `bots.json`。单机和局域网查世界里的 `minebot/local.json`。使用 `body` 查文件，别用主人 `owner`、伙伴编号 `id` 或昵称。

**已上线过的伙伴**应同时有 `world/minebot/<body>.state` 和对应的原版角色文件。26.x 使用 `world/players/data/<body>.dat`，1.21.11 使用 `world/playerdata/<body>.dat`。仅登记、从未成功放入世界的身份可能还没有这对文件。

`.state` 的开头依次为 `v1`、世界目录名、`id`、`body`、`owner` 和内部登记名 `name`。核对这几项后再看后面的字段。

| 记录尾部 | 含义 |
| --- | --- |
| `LEFT <SHA-256>` | 存活并正常离线 |
| `DEAD <SHA-256> v2 <死亡 UUID> AUTO` | 普通死亡。主人回来、身份和地点符合条件时可继续尝试复活。`stop` 不取消自动复活 |
| `DEAD <SHA-256> v2 <死亡 UUID> MANUAL` | 已取消自动复活，需主人主动 `join` 并通过检查 |
| `DEAD <SHA-256> v2 <死亡 UUID> HARDCORE` | 极限死亡，禁止复活。不得更换身份来恢复背包 |
| `DEAD <SHA-256>` | 旧格式。交给游戏复核死亡证据和世界模式。普通世界可能自动复活，极限世界禁止复活 |
| `ACTIVE …` | 停服后仍有该标记表示退出尚未核实。若含 `INTENT` 或 `INTENT PAID`，重生锚结算可能中断，禁止重放或自行补扣 |

用 Windows PowerShell 在测试服目录做只读比对。先替换 `$body`，1.21.11 把 `$playerDir` 改成 `playerdata`。`True` 只说明状态尾部格式及整个 `.dat` 的 SHA-256 相符。仍需核对身份，游戏还会检查原版数据、退出标记和死亡证据。

```powershell
& {
    $world = 'world'
    $body = '换成伙伴的 body UUID'
    $playerDir = 'players/data'
    $record = Get-Content -Raw -Encoding UTF8 -LiteralPath "$world/minebot/$body.state" -ErrorAction Stop
    $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath "$world/$playerDir/$body.dat" -ErrorAction Stop).Hash.ToLowerInvariant()
    $uuid = '[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}'
    $record -cmatch " (?:LEFT $hash|DEAD $hash(?: v2 $uuid (?:AUTO|MANUAL|HARDCORE))?)\z"
}
```

Linux 下将 `body` 设成伙伴 UUID，26.x 运行 `sha256sum "world/players/data/$body.dat"`，1.21.11 运行 `sha256sum "world/playerdata/$body.dat"`。与紧跟在 `LEFT` 或 `DEAD` 后面的摘要逐字比对。不要公开完整档案、个人标识或日志。

**若看到 `ACTIVE`、身份矛盾、未知状态、应有文件缺失或摘要不符，立即保留整套现场。** 暂停在该副本上重装或试登录。不要改写 `.state`、拼接 `.dat_old`、删除登记、换 UUID 或重复结算物品和经验。需要恢复时另取已核实的完整备份。

## 3. 保留副本，再按需移出组件

停服后在实例和源码目录之外的受限位置保留完整副本，注明日期、游戏版本、模组版本和摘要。升级前、升级后各留一份，勿覆盖旧副本。

- 整个世界目录，保留原目录名、区块、玩家数据、统计、进度和 `world/minebot` 下的所有文件，包括登记、`profiles.json`、每个 `.state` 以及可能存在的 `profiles.lock`。别在 `minebot` 内放额外备份文件。
- 测试服的 `config/minebot`、启动设置、白名单、原模组及依赖。另保留实例级 `minebot-data/usage.json`（若存在）。每日模型用量按 UTC 统计，回退世界时保留最新用量。
- 如用过 Linux 设置工具，由管理员在独立受限位置成对保管 `/etc/minebot/provider.json` 和 `/etc/minebot/api-key`，保留属主、所属组和权限。多个实例可能共用这对文件。停用模组无需更改它们。恢复前先[核对权限和硬链接数](setup.md#核对默认配置的权限)。

**只在卸载时**把实际安装的 MineBot 从 `mods` 移到单独的保留目录，例如 `minebot-0.3.0+mc26.4-fabric.jar`。对照清单恢复本次改过的配置，保留其他模组仍需的 Fabric API、Carpet 等依赖。若保留 Carpet，MineBot 的命令保护已随模组移除。不要对保留名或 UUID 使用 `/player`。

## 4. 核对卸载与同版重装

1. 用原启动器、世界目录名、正版验证和白名单设置重启。检查日志中未加载 MineBot。控制台的 `help minebot` 和 `help ai` 应找不到本模组的命令。
2. A 进入同一世界，核对背包、经验、位置和区块。确认没有自动出现的伙伴。正常保存停服，再核对伙伴的记录和原版文件摘要与卸载前一致。
3. 如需试装回来，停服时恢复同版 JAR、依赖和原配置，保持模型关闭。先查 `/minebot status` 和 `/minebot limit`，对正常离线者按当前昵称 `join`。核对位置、生命和物品，确认没有重放任务。死亡角色先按第 2 节区分自动、手动和极限状态。

## 从 0.2.0 迁移并完整回退

1. **准备旧样本。** 用专门生成的 0.2.0 测试世界，按旧版操作正常下线并停服。按第 3 节保留整套升级前副本和当时的校验值。将其复制到另一空目录，保持游戏版本和世界目录末级名称，关闭模型，只在副本里替换为对应的 0.3.0 候选 JAR。
2. **检查迁移。** 单机或局域网首次读取并通过校验后，将 `minebot/local.json` 从 `schema 1` 按原数组顺序迁至 `schema 2`。独立服读取 `config/minebot/bots.json`，按本世界内每位主人首次导入的顺序，将静态绑定写进 `minebot/membership.json`，原配置保留。此后登记顺序按 `order` 固定，调整配置行顺序、改昵称或离线都不改变优先级。
3. **核对名额与身份。** 同一主人原有两位时，默认只开放第一位。查 `/minebot limit` 和 `/minebot status`，让管理员将上限调到 2，再按昵称叫回已解冻者，核对背包和外观。若静态绑定被移除或改主，原登记仍占名额，新旧主人都不能接管有争议的身份。停服后对照备份恢复原绑定，再启动核验。超过 255 条或身份矛盾时保留原文件，暂停受影响的登记和上线，切勿截断名单或删除世界登记来重新排序。
4. **重启再回退。** 正常保存并重启候选版，复查顺序、名额和物品。再按第 1–3 节停服、保留升级后副本。在另一个空目录恢复**同一时间点的旧世界、原版玩家数据、MineBot 记录、配置、旧 JAR 和依赖**。保留最新模型用量，保持模型关闭。先比对恢复文件摘要，再用旧版启动并核对姓名、物品、经验、方块和锚余量。将卸载、同版重装和完整恢复的实际结果分别记入[发布检查表](release-checklist.md)。
