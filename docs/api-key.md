# MineBot · 服主怎样添加 API Key

**只用固定口令可以跳过整页。** 跟随、急停、状态查询和已实现的生存技能都在服务器里运行。需要英文自然语言时，服主再配置模型。请把真实密钥留在自己的终端里，不要发到聊天、GitHub、游戏指令或服务器控制台。

先读[安装设置工具](ops/setup.md)。它是单独的 64 位 Linux 管理工具，服务端模组包里没有这个程序。下面假设服主已经准备好专用服务组、安装目录和 Java 25。

## 第一次设置

1. 在模型服务商那里创建一把 MineBot 专用密钥。服务商如果提供额度上限，建议先设一个小额度。准备好完整的 Chat Completions 兼容 HTTPS 地址和模型名。
2. 在服主的 Linux 终端运行以下命令。

```sh
sudo minebot setup
```

3. 按提示填写，看到 `Target` 时停一下，检查完整网址，确认域名和路径都正确。若发现写错，请退出后重来。

| 终端提示 | 需要填写什么 |
| --- | --- |
| `HTTPS endpoint` | 完整地址，例如 `https://example.invalid/v1/chat/completions`。这是示意地址，请换成服务商文档给出的真实地址 |
| `Model` | 你有权使用的模型标识 |
| `API key (hidden)` | 粘贴专用密钥，按回车。看不到字符是正常的 |
| `Send one paid test request? [y/N]` | 按回车跳过测试。输入 `y` 才向上面的网址发一次固定短句，可能收费 |

4. 跳过连接测试会保存配置，并显示 `Configured, unverified`。如果选择测试，只有成功后才会启用新配置。测试失败时保留上一套正常配置。
5. 保存密钥和开启计费调用是两步操作。服主还需要在游戏服务端启用 AI，指定允许使用的玩家和额度。默认关闭。安装指引和当前开发进度见[项目主页](../README.md)。

## 怎样换密钥或服务商

重新运行同一条命令，输入新密钥。换地址时不能拿现用的密钥重新试。若要验证新配置，可以在向导里主动选择测试。确认新配置可用后，再去服务商处撤销旧密钥。如果旧密钥已泄露，应立即在服务商处撤销。

看到 `New configuration is active` 和清理警告时，新密钥已经写入成功。先别撤销新密钥。请按[恢复步骤](ops/setup.md)检查残留文件。

服主配置一套模型服务，授权玩家的伙伴共用。昵称和皮肤变化不影响密钥。不要让所有玩家都能消耗你的额度。

| 看到的状态 | 含义 |
| --- | --- |
| `Not configured` | 未设置 |
| `Configured, unverified` | 已保存，尚未验证 |
| `Last request succeeded` | 上次调用成功 |
| `Authentication failed` | 检查服务商、密钥和模型权限 |
| `Rate limited` | 查看速率限制或服务商额度 |
| `Connection failed` | 检查地址、证书或网络。也可能是服务商返回异常 |

## 文件在哪里

向导将地址、模型和配置编号写进 `/etc/minebot/provider.json`，把相同编号和密钥写进 `/etc/minebot/api-key`。请勿分开替换。目录归 `root:minebot`，权限为 `0750`，两个文件为 `0640`。密钥文件是受文件权限保护的明文。同一服务组和同一游戏进程中的其他模组也可能读到它。只添加可信成员和模组，备份同样需要保护。

向导使用 [Java 25 的隐藏输入](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/io/Console.html)。关于最小权限和轮换，参见 [OWASP 密钥管理指南](https://cheatsheetseries.owasp.org/cheatsheets/Secrets_Management_Cheat_Sheet.html)。
