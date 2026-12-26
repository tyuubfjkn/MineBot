# 伙伴怎样核对英文请求

[英文指令表](../commands.md)里的 `/ai MineBot {follow}` 直接由服务端处理。带宾语的 `/ai MineBot {Follow me.}` 属于自然语言。后者需要服主启用模型并授权玩家。以下例子只使用模拟回复。

## 一句话下矿

```text
/ai MineBot {Mine three blocks from this iron vein, then come back and give me the drops.}
```

这句话允许三个动作。服务器把这次点名的伙伴临时编号为 `b1`，逐项核对玩家原话和模型回复。模型应该给出这样的结果。

```json
{
  "plans": {
    "b1": [
      {"action": "mine_iron", "target": "pointed", "count": 3},
      {"action": "return_to_owner", "target": "owner", "count": 0},
      {"action": "deliver", "target": "owner", "count": 0}
    ]
  }
}
```

玩家只需输入上面的英文。具体矿块由服内准星记录决定，模型不能填写坐标。合法的回复也得通过后续现场检查。比如有人把原矿换成同种矿，或主人已经叫停，旧回复都不能让伙伴开挖。

## 几种容易误会的说法

| 你的意思 | 输入的英文 | 允许的结果 |
| --- | --- | --- |
| 跟我走 | `Follow me closely.` | 跟随 |
| 一起撤离 | `Fall back with me.` | 撤离 |
| 指定两块矿 | `Dig out two blocks of this iron vein.` | 目标为所指矿脉，数量为 2 |
| 预览三格桥 | `Build a three-block bridge.` | 只预览。仍需主人亲自用 `/ai MineBot {confirm}` |
| 询问原因 | `Why did you stop?` | 只能查已有记录，不能触发急停 |
| 暂时别挖 | `Don't mine yet.` | 不授予采矿权限。若正在采矿，请用 `/ai MineBot {stop}` 立即叫停 |
| 别停 | `Don't stop.` | 不能据此执行停止 |
| 挖完再停 | `Stop after mining.` | 没有明确的采矿目标和数量，需要再说明 |

可用的英文句式有范围。尽量写清动作、数量和顺序。遇到无法核实的说法可以改用固定口令。

你可以给伙伴起名叫 `Tomorrow`。输入 `/ai Tomorrow {Tomorrow, mine three iron ore blocks.}` 时，开头这个词也可能表示“明天”。遇到这类常见的时间、条件或否定词，伙伴会请你说清楚。直接用 `/ai Tomorrow {mine iron 3}` 就能明确授权。程序无法识别英语中所有可能的歧义。

## 同时叫两名伙伴

```text
/ai MineBot,Nova {MineBot, mine the iron block I'm pointing at. Nova, follow me.}
```

这个例子把两人的分工分别记在 `b1` 和 `b2` 名下。第一名得到挖一块铁矿的授权，第二名只能跟随。回复若交换两人的任务、增加第三名伙伴、擅自多挖一块，或夹带额外指令，整批都会被拒绝。回复通过后，服务器还要逐一检查每名伙伴是否仍在等这个请求。

## 怎样复核

[公开例句](../../src/test/resources/fixtures/intents.json)和[单元测试](../../src/test/java/dev/minebot/model/PlanCodecTest.java)一起维护。按[构建说明](baseline.md)准备环境，在项目目录运行以下命令。

```powershell
.\gradlew.bat :test --tests 'dev.minebot.model.PlanCodecTest'
```

另一次独立检查把合成英文和模拟 JSON 直接交给构建出的模组。582 次检查中，86 次得到预期的步骤与分工，496 个错误或越权结果未获执行许可。覆盖重复字段、截断结果、伪造确认、交换分工、否定句、时间和频率表达与昵称重名等情况。这个数字只衡量本地校验行为，不能推算真实模型的理解准确率。
