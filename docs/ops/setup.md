# MineBot · Linux 服主设置向导

只在受信任的 Linux 管理终端使用。工具独立打包，不放进 `mods/`。设置只保存服务商参数和密钥，不会开启游戏内模型权限或填入预算。先读[密钥说明](../api-key.md)。

## 构建和安装

管理员向导使用系统目录 `/etc/minebot`。同一系统上使用该目录的实例共用服务地址和密钥。即使在另一个游戏目录下运行，轮换也会影响这些实例。练习时请跳到本页的[无特权演练](#无特权演练)，使用假密钥并跳过连接测试。

项目根目录使用 JDK 25 执行 `./gradlew :admin:test :admin:distZip`。Windows 用 `.\gradlew.bat :admin:test :admin:distZip`。产物是 `admin/build/distributions/minebot-admin.zip`。随包提供 Google 开发的 Gson 2.15.0，采用 [Apache License 2.0](https://github.com/google/gson/blob/gson-parent-2.15.0/LICENSE)，许可文件为 `licenses/gson-LICENSE.txt`。

下面是隔离测试机上的首次安装示例，请从源码根目录执行。若使用解压好的开发验收包，请在包的顶层执行，把下方解压命令换成 `sudo unzip minebot-admin.zip -d /opt`。先确认 `/usr/bin/java` 为 Java 25，专用服务组 `minebot` 已存在，只有运行游戏的低权限服务账号属于该组，服务进程已获得组权限。使用可信构建，先确认安装目标和链接名均未被占用，安装目录及上级目录只允许管理员修改。

```sh
/usr/bin/java -version
getent group minebot
sudo unzip admin/build/distributions/minebot-admin.zip -d /opt
sudo ln -s /opt/minebot-admin/bin/minebot /usr/local/bin/minebot
sudo install -d -o root -g minebot -m 0750 /etc/minebot
sudo minebot setup
```

若 sudo 的搜索路径不包含 `/usr/local/bin`，使用 `sudo /opt/minebot-admin/bin/minebot setup`。管理员入口固定使用 `/etc/minebot`，不接受目录参数，启动 Java 时清空继承的环境变量。首次安装要求独立、空白的目录，无符号链接和额外 ACL，文件系统支持同目录原子重命名。目录必须是 `root:minebot 0750`，两个文件由向导设置为 `root:minebot 0640`。同一个游戏进程内的模组也能读取密钥，只安装可信模组。

## 首次设置和轮换

1. 输入完整的 HTTPS Chat Completions 地址，包括服务商要求的路径。只接受最长 2048 个可见 ASCII 字符，不能带用户信息、查询参数或片段。模型名为 1–256 个英文字母、数字、点、下划线、冒号、斜杠或连字符。
2. 核对 `Target` 显示的地址，尤其是域名和端口。只在 `API key (hidden)` 提示下粘贴密钥，使用 1–4096 个非空格的可见 ASCII 字符。不要把密钥写进参数、网址、聊天、日志或脚本。禁用终端录制和 HTTP 调试。向导要求交互终端，每次重设都要输入密钥，换端点还会拒绝当前使用的旧密钥。
3. 看到 `Send one paid test request? [y/N]` 时，回车、`n` 或 `no` 会直接**保存并替换**配置，零请求，显示 `Configured, unverified`。轮换时建议明确输入 `y` 或 `yes`，向导才会向刚确认的地址发一条可能计费的请求。测试只使用固定短句 `Reply OK.`，最多 8 个输出 token，不发送游戏数据，不跟随重定向，不自动补试。
4. 连接上限 5 秒，完整回复等待上限 60 秒，正文最多 64 KiB。测试通过才保存并显示 `Last request succeeded`。401/403 显示 `Authentication failed`，429 显示 `Rate limited`，其他失败显示 `Connection failed`。测试失败保留原文件。没有文件时初始提示为 `Not configured`。
5. 再次运行同一命令即可轮换。确认服务已加载并成功使用新配置后，在服务商处撤销旧密钥。向导不会自动重载游戏服务或撤销密钥。若怀疑泄露，先在服务商处撤销。

## 核对默认配置的权限

游戏启动时若从 `/etc/minebot` 读取配置，会核对目录的真实路径以及下表中的信息。目录和两个文件都不能是符号链接。系统无法提供所需的 Unix 文件信息，或检查不通过时，游戏会拒绝加载这套模型配置。

用下面的命令查看权限、属主、所属组、硬链接数和路径，无需显示密钥内容。

```sh
sudo stat -c '%a %U:%G %h %n' /etc/minebot /etc/minebot/provider.json /etc/minebot/api-key
```

| 路径 | 权限 | 属主和组 | 硬链接数 |
| --- | --- | --- | --- |
| `/etc/minebot` | `0750` | `root:minebot` | 不限 |
| `/etc/minebot/provider.json` | `0640` | `root:minebot` | 1 |
| `/etc/minebot/api-key` | `0640` | `root:minebot` | 1 |

两个文件都必须是普通文件。恢复备份时，请把它们成对复制回来，别用硬链接。

游戏启动时不复查额外的访问控制列表（ACL）。仅看权限位仍可能漏掉额外授权。系统若有 `getfacl`，可用 `sudo getfacl -p /etc/minebot /etc/minebot/provider.json /etc/minebot/api-key` 复核。首次设置前只检查目录。

向导要求 64 位 Linux、本地支持 POSIX 权限与扩展属性的文件系统，以及支持原生调用的 Java 25。启动脚本给独立管理进程启用原生访问。向导通过只读的 `llistxattr` 检查目录、已有配置和临时文件，拒绝带额外访问 ACL 或默认 ACL 的对象。无法完成检查时停止设置。两个入口采用相同检查，不依赖 `getfacl`。不要在操作期间修改目录权限或内容。

## 服务商回复的要求

设置向导和游戏都要求 HTTP 200，正文是一个完整的 UTF-8 JSON 对象，各层都不能有重复字段。顶层的 `error` 必须省略或为 `null`。只看 `choices` 的第一项，`message.content` 必须是非空白字符串，`finish_reason` 可以省略，提供时必须是字符串 `"stop"`。截断、结束原因是数组或 `null`、正文同时包含错误信息，都会被拒绝。

测试成功说明可以收到完整的文字回复。游戏还会核对动作、参数、权限和当前环境。服务商能回答测试短句，不代表它能稳定生成可执行的计划。

## 配对、回滚和异常中断

两份文件都用 UTF-8。每次安装生成新的随机 UUID。`provider.json` 保存字符串 `id`、`endpoint`、`model` 和布尔值 `verified`。`api-key` 第一行是同一 UUID，第二行是密钥，两行均以 LF 结尾。读取方必须拒绝缺失、损坏或代号不同的组合，不能向端点发送另一组的密钥。

向导创建 `.setup.lock` 防止并发写入，先写同目录临时文件，保留旧密钥副本，再依次原子替换密钥和服务商文件。第二步失败时恢复旧密钥，首次安装则撤回新密钥。正常退出会清理临时文件和锁。两次重命名无法保证断电时同时提交。

**看到 `New configuration is active` 时，新配置已在磁盘上生效。** 两次替换均已成功，但清理旧密钥副本 `.previous-*` 或锁文件等操作遇到错误。向导返回成功并显示清理警告。不要撤销新密钥，先确认游戏服务加载的是哪一组配置，再安全处理残留文件。旧密钥副本也必须按密钥保护。

遇到锁、残留文件、存储故障或配对异常时，先停用模型请求，确认没有设置进程仍在运行。管理员应在受保护环境检查权限及两份代号。若只是残留锁且已确认配对完整，可由管理员移走残留锁。若代号不同、文件缺失或回滚失败，保留原目录供恢复，使用受限备份恢复同一组文件，或新建专用空目录并重新设置。不要拼接不同版本，也不要将临时密钥文件放入项目或普通日志。

## 无特权演练

仅练习向导时，保持游戏策略 `enableAI=false`，使用假凭据，跳过联网测试。普通 Linux 用户可在受信任的本地文件系统创建专用临时目录，目录属主及所属组须与当前用户的 UID 和主 GID 对应。以下命令在解压后的 `minebot-admin/` 目录中执行，**不要使用 sudo**。

```sh
stage=$(mktemp -d)
./bin/minebot setup --directory "$stage"
stat -c '%a %U:%G %n' "$stage" "$stage/provider.json" "$stage/api-key"
```

传入绝对路径，首次建议使用空白的 `0700` 目录（也接受专用的空白 `0750` 目录），成功后变为 `0750`，文件为 `0640`。重复演练可使用同一专用目录，只允许存在配对文件。用户的主组也会获得读取权限，因此不要用真实密钥演练。此模式不修改系统目录。

**游戏不会自动读取这个临时目录。** 如果只想熟悉向导，到这里就完成了。如果已备好本机模拟 HTTPS 服务，要联调空白测试服，先核对向导保存的地址确实指向本机，使用假密钥。保持同一用户和终端，切到[测试服目录](install.md)，在启动时明确指定刚才的目录。

```sh
test -n "$stage" && test -f "$stage/provider.json" && test -f "$stage/api-key" &&
  java -Dminebot.providerDir="$stage" -jar fabric-server-launch.jar nogui
```

`-Dminebot.providerDir` 必须放在 `-jar` 前。目录要用绝对路径。每次启动联调服都要指定，省略时仍会读取默认的 `/etc/minebot`，其中的真实配置可能产生费用。游戏是否允许发送还取决于[玩家、世界和用量策略](../api-key.md)。
