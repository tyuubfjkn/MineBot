# MineBot · 假人的皮肤和外观

[英文指令速查](commands.md) · [技术设计](minebot-v0.3.md)

每名在线伙伴都要有[头顶生存状态](survival-status.md)。它独立于原生名牌和皮肤，即使换肤失败也要显示生命、饥饿、当前动作和必要的求助信息。

单机和局域网房主在启动器所选实例中准备 `config/minebot/skins.json`，重进世界后从 [MineBot 面板](testing/singleplayer.md)或聊天指令选择。独立服由服主准备同一格式的目录。玩家可以给自己绑定的每个伙伴单独选择外观。**选好皮肤后，伙伴下次上线时生效。** 在线换肤不会让它强制退出或重生。可以先看[服务端验证记录](testing/appearance.md)，[两台原版客户端的实际画面](testing/vanilla-clients.md)仍待验收。

## 在游戏里怎么用

假设 MineBot 和 Nova 是两个已绑定的伙伴，服主已经录入了两套皮肤。这里的 Frostfox 和 Copper 只是示例名称。

| 英文指令 | 效果 |
| --- | --- |
| `/ai MineBot {skin list}` | 查看服务器上可用的皮肤 |
| `/ai MineBot {skin set Frostfox}` | MineBot 在线时，请求检查 Frostfox |
| `/ai Nova {skin set Copper}` | Nova 在线时，给它单独选择 Copper |
| `/ai MineBot {skin status}` | 查看下次上线使用的选择、检查进度或失败提示 |
| `/ai MineBot {skin reset}` | 清除选择和缓存，指定下次上线使用默认外观 |

四种口令都不调用语言模型，每次点名一位伙伴。只有 `skin set` 查询服主指定的游戏名和对应档案。改名、查状态和普通聊天不会重新查游戏名。核对签名时游戏自带的验证服务可能需要联网。列表、状态和重置也能在伙伴离线时使用。

输入 `skin set` 后，查看 `skin status` 的**完整回复**。`Checking` 和 `Loading` 表示还在查询和核对，`Saving` 表示正在写入存档。此时请稍等再查。出现 `Skin lookup or verification failed.` 表示这次选择失败，即使后面还有 `Selected`，也只代表保留的旧选择。没有失败或进度提示、只显示 `Selected Frostfox for next join.` 时，才算选好了 Frostfox。重置后等到 `Default skin for next join.` 再重新上线。

连续选择时，只有当前选择能报告成功。重置会取消旧查询。离线前尚未核对完的选择会失效，已经通过核对并开始保存的内容仍会按顺序写入。查找失败会保留原来通过验证的选择。若提示 `Profiles are disabled`，请服主检查世界存储空间和权限，保留原档案，排除故障后再重启检查。

## 选好后怎么生效

1. 等伙伴完成手头工作。主动让伙伴离线会停止任务。
2. 依次输入 `/ai MineBot {leave}` 和 `/ai MineBot {status}`。等状态显示离线，再输入 `/ai MineBot {join}`。你和其他玩家都可以留在游戏里。
3. 现在应当能看到新外观。重置后也按这个顺序操作。若仍是默认外观，先用 `/ai MineBot {skin status}` 检查选择。

重启测试服后，伙伴上线时会重新检查已存的签名。检查和读取生存存档同时进行。皮肤检查超过 2 秒时，本次上线改用默认外观。等签名服务恢复后再查一次状态，确认选择有效后让伙伴正常离线、上线。这 2 秒只针对皮肤缓存，和语言模型的等待时间无关。

## 服主如何准备皮肤

1. 先在独立空世界按[首次上线说明](testing/first-join.md)登记伙伴。可以直接用默认外观。[随包样例](../src/main/resources/examples/skins.json)的列表为空。
2. 需要自选外观时，在测试服目录新建 `config/minebot/skins.json`。用下面的格式，把 `ExampleFox` 和 `ExampleCopper` 换成你有权使用外观的 Java 版游戏名。只需要一个外观时，可去掉第二行条目和第一行末尾的逗号。不填登录密码、API Key、图片网址或路径。

```json
{
  "skins": [
    {"name": "Frostfox", "player": "ExampleFox"},
    {"name": "Copper", "player": "ExampleCopper"}
  ]
}
```

3. 保存为 UTF-8，重启这台测试服。输入 `/ai MineBot {skin list}` 核对目录，再给在线伙伴选一套。`name` 代表外观简称，`player` 只提供外观来源。它们都不会改掉伙伴的登录身份。

两个字段各用 1 至 16 个英文字母、数字或下划线。简称忽略大小写，不可重复。整个文件最多 32 条、16 KiB。无效目录会停用自选皮肤，日志会提示 `Custom skins disabled. Check skins.json.`。缺少文件时直接使用空目录。

已验证的选择保存在该世界的 `minebot/profiles.json`，包括来源 UUID、纹理资料和原始签名。请像保护世界存档一样保护它。来源玩家改过外观时，可以重新执行 `skin set`。重启后会再次核对缓存和目录，核对不通过时使用默认外观。签名服务短暂不可用时，过至少 5 秒再用 `skin status` 复查。验证缓存不会重新拉取玩家资料。

当前版本没有 PNG 上传功能，也不接收聊天中的图片网址。不要同时让其他改肤器管理同一位伙伴。

## 身份、外观和装备分开保存

| 项目 | 处理方法 |
| --- | --- |
| 角色身份 | 固定伙伴 ID 绑定角色 UUID 和主人。皮肤来源只用于取得外观，不替换身份。改名或换肤不更换角色、背包、权限或生命值 |
| 普通皮肤 | 每位伙伴有独立的外观选择和签名缓存。请求新外观失败时保留上次选择。上线时仅采用当前目录中验证通过的缓存，否则使用默认外观 |
| 昵称与名牌 | 指令和给主人的回执使用当前昵称。头顶额外两行显示生命、饥饿和当前状态。发给 Tab 列表的游戏档案使用登记名，例如 `MB-Scout`。原生名牌、头像和列表的画面仍待双客户端验收 |
| 盔甲、工具与动作 | 以游戏实际穿戴、手持和操作为准。盔甲可能挡住皮肤。换肤不赠送装备，不改变属性，不触发新任务 |
| 披风、高清纹理、自定义骨骼或表情 | 首版不承诺在原版客户端上实现。以后有需要时再评估额外客户端模组 |

## 为什么不能只装一个模组

* [Carpet 26.4.1 的假人创建代码](https://github.com/gnembon/fabric-carpet/blob/v26.4.1/src/main/java/carpet/patches/EntityPlayerMPFake.java#L60-L124)会解析游戏档案。仅为换皮肤重新生成假人还可能改变位置和生命值，因此不用重生来刷新外观。
* [Carpet PRY 的假人皮肤规则](https://github.com/brokeyuan/Carpet-PRY-Addition/blob/master/docs/rules_en.md#L108-L144)提供默认、跟随召唤者和统一皮肤选项，作用于本次会话。借鉴其隔离真实玩家外观的做法。MineBot 自己维护每个伙伴的选择，避免两个模块同时覆盖皮肤。
* [SkinRestorer](https://modrinth.com/mod/skinrestorer) 有 26.4 版本。[官方命令说明](https://github.com/Suiranoil/SkinRestorer/wiki/Commands)列出了按游戏名和图片网址设置皮肤的方式。需要单独验证对在线认证服、Carpet 假人和旁观玩家的兼容性。
* [FabricTailor](https://github.com/samolego/FabricTailor) 将高清皮肤和自定义披风列为装有相应模组的玩家才能看到的效果。普通皮肤和这些额外效果分开评估。

## 隔离测试怎么做

先用一个假人、两个客户端检查正常进入和晚加入时的显示。再用两名假人分别选不同皮肤，测试改名、重登、服务器重启、穿脱盔甲、皮肤服务不可用和真人同场。验证真人外观不变，角色身份与物品不变，其他玩家无法代改。在线刷新不可靠时明确提示「下次上线生效」，不强制断线，不打断施工。皮肤服务故障不能阻塞跟随、急停和任务执行。
