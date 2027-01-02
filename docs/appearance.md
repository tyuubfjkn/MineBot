# MineBot 0.6.0 伙伴名字与皮肤

改名保存成功后用新名字下令。皮肤在**下次上线**时生效。两项都保留原伙伴的身份、主人、生命和背包。查生命、饥饿和动作请看[头顶状态](survival-status.md)。

## 改名和恢复名字

```text
/minebot bot rename MineBot Atlas
/minebot bot status Atlas
```

建议用一个容易和真人、其他伙伴区分的短名字。`all` 是保留字，不要以 `@` 开头或含空格、逗号、花括号。名字比较时忽略大小写。若看到 `Saving profile`，等保存完成再退出世界。用 `/minebot bot resetname Atlas` 恢复这位伙伴的初始名字。保存失败时仍用旧名，先检查存档，别重建伙伴。

**显示名和身份分开保存。** 改名成功后，近处头顶首行、Tab、加入与离开消息、死亡与复活提示和 MineBot 面板按已保存的名字显示。名字下方是生命、饥饿和当前动作。改名不换身体或 UUID。指令用 `/minebot bot status` 列出的称呼。服主预设的注册名（例如 `MB-Scout`）没有昵称时就是初始称呼，自动生成的 `MB-…` 内部账号留给游戏识别。

**计分板队伍限制**　在 26.1.2 和 1.21.11 中，若伙伴已加入真实计分板队伍，MineBot 保留队伍成员、碰撞、友伤和名牌规则，暂停显示这位伙伴的附加标签。原版名牌可能露出内部 `MB-…` 名字。离开该队伍后可恢复昵称标签。无需改动队伍来下令，仍按当前昵称操作。

## 用显示名切换伙伴模式

0.6.0 的 `/gamemode` 支持在线伙伴的当前显示名。例如，有原版 `/gamemode` 权限时，用 `/gamemode creative Atlas` 切到创造，用 `/gamemode survival Atlas` 切回生存。拥有伙伴或能改名不会授予这项权限。普通换肤无需切换模式。各版本的验证范围见 [0.6.0 上下文与游戏测试记录](testing/context-0.6.md)。

- 显示名重名时，核对候选项里的玩家或伙伴身份，点选目标填入带唯一 UUID 的指令，确认后发送。也可直接输入在线目标的完整 UUID。
- 原版玩家选择器仍按原版规则解析。选择器中的 `name` 不会按伙伴昵称改写，还可能匹配真人。
- 伙伴可用生存、创造、冒险模式。单独指定伙伴切换旁观会被拒绝，批量切换旁观时会跳过伙伴，其他玩家仍可能受影响。

## 在游戏里怎么用

先用 `/minebot bot skin list` 查看可选简称。提示 `No custom skins configured.` 时可继续使用默认外观，或请房主[准备皮肤目录](#服主如何准备皮肤)。假设 Atlas 已经在线，列表中有 Frostfox。

```text
/minebot bot skin set Atlas Frostfox
/minebot bot skin status Atlas
```

每次只给一位伙伴选皮肤。`skin set` 要求伙伴在线，会查询目录指定的游戏档案。`skin status` 和 `skin reset` 在伙伴离线时也能用。换肤不调用语言模型，游戏的档案查询和签名核验可能联网。

| 看到的完整状态或关键词 | 下一步 |
| --- | --- |
| `Loading`、`Checking`、`Saving` | 仍在查询、核验或保存，保持伙伴在线，稍后复查 |
| `Selected Frostfox for next join.` | 前面没有失败或等待提示时，选择已就绪 |
| `Skin lookup or verification failed.` | 这次请求失败。其后的 `Selected` 可能是旧选择。核对来源游戏名和网络 |
| `Cached skin unavailable.` | 本次无法使用缓存。签名服务恢复后至少等 5 秒，再查一次状态 |
| `Profiles are disabled` | 保留存档并请房主检查存储空间、文件权限和完整备份 |

## 选好后怎么生效

1. 先完成正在做的任务并收好矿物。下线会中止当前工作。
2. 输入 `/minebot bot leave Atlas`，用 `/minebot bot status Atlas` 确认离线后再发 `/minebot bot join Atlas`。
3. 要恢复默认外观，输入 `/minebot bot skin reset Atlas`。等状态显示 `Default skin for next join.` 后，再按上一步下线、上线。

选择新皮肤不会强制重生。若上线时没有可用缓存，伙伴会使用默认外观。重启后需要重新核验缓存，核验超时也可能显示默认。来源玩家更换皮肤后，重新执行 `skin set` 才会查询新档案。

## 服主如何准备皮肤

单机和局域网由原房主打开启动器所选实例的游戏目录，独立服由服主打开服务端目录。文件位置都是 `config/minebot/skins.json`。缺少文件时目录为空，[随包样例](../src/main/resources/examples/skins.json)也为空。

```json
{
  "skins": [
    {"name": "Frostfox", "player": "ExampleFox"},
    {"name": "Copper", "player": "ExampleCopper"}
  ]
}
```

把 `player` 换成你有权使用其外观的 Java 版游戏名。`name` 是玩家在指令里选择的简称。两个字段均限 1–16 个英文字母、数字或下划线，简称忽略大小写且不可重复。文件用 UTF-8 保存，最多 32 条、16 KiB。不填写登录信息、密钥、图片路径或网址。当前不支持上传 PNG。

单机重新进入世界，独立服正常重启后用 `/minebot bot skin list` 核对。格式错误会停用自选皮肤。选择和签名缓存随世界保存在 `minebot/profiles.json`，包含来源 UUID、纹理和签名，备份时一并保护。避免多个换肤模组同时管理同一位伙伴。
