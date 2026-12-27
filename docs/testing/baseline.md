# T01 构建与加载基线

MineBot 的构建目标是 Minecraft Java 26.4 Fabric。客户端和独立服使用同一份 `build/libs/minebot.jar`。[单人试玩实测](singleplayer.md)记录内置服和客户端结果。空白独立服与叠加模组服的早期启动记录见[独立测试服实测](dedicated.md)。

## 固定版本

| 组件 | 版本 | SHA-256 |
| --- | --- | --- |
| Gradle 发行包 | 9.9.4 bin | `b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b` |
| Gradle Wrapper JAR | 9.9.4 | `621008afc4f5d59357fcf06ffa644dd5aade5e091bdc363742710445f73cdaf8` |
| Fabric Loom | 1.20.2 | `c4ecf8222f1429a4ff28acc11f6af3f245ca9cfa2ea732f167d2ddbfe649394e` |
| Fabric Loader | 0.20.1 | `d0c5a082e07410aaff9de7ab196aa6b4236002870f9ba3ad5c1260fcce5110ad` |
| Fabric API | 0.169.4+26.4 | `789eaeb483dc47eb26946550e3df675c44051d92f7c5d1658a585e9c5fcc29a7` |
| Carpet | 26.4.1+v261219 | `52e418c67dbc2170f9775cb9ca1a2570177f45876b3e53a54485f26fdcdadfbc` |

构建会从官方 GitHub Release 获取 Carpet，并在加入编译和运行类路径前核对 SHA-256。[Carpet 发布页](https://github.com/gnembon/fabric-carpet/releases/tag/v26.4.1)

Wrapper 来自 Gradle 9.9.4，启动脚本保留 Apache License 2.0 声明，完整许可证随 Wrapper JAR 收录于 `META-INF/LICENSE`。[Gradle 源码](https://github.com/gradle/gradle/tree/v9.9.4/gradle/wrapper)

## 本地复测

在项目根目录的 PowerShell 运行，将第一行的路径替换为本机 JDK 25 的安装目录。这些环境变量只作用于当前进程及其子进程。

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-25'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
$env:GRADLE_USER_HOME = "$PWD\.gradle-local"
java -version
.\gradlew.bat --version
.\gradlew.bat tasks --all
.\gradlew.bat runGameTest --rerun-tasks
.\gradlew.bat clean build :admin:test runGameTest
jar tf build/libs/minebot.jar
```

GameTest 仅使用带标记且加锁的 `build/run/gameTest/minebot-26.4`，生成空白世界，绑定回环地址并开启正版验证与白名单。结束时回收测试世界。异常中断后仅清理能确认归属的内容，遇到链接或陌生目录则停止。结果写入 `build/test-results/gameTest/results.xml`。单元测试与服主管理工具使用 JUnit Jupiter。

## 2026-12-25 实测

环境为 Windows 11 x64、Temurin 25.0.5.1+2。加载探针由 Fabric 调用，在实际游戏刻中检查服务端环境、四个依赖版本及 MineBot 的就绪状态。

| 场景 | 实测结果 |
| --- | --- |
| 初始加载探针，尚未注册生产入口 | 原版 `minecraft:always_pass` 通过；`minebot-gametest:boot_test_server_only_boot` 报告 `MineBot did not initialize on the server on tick 0`，进程退出码 1 |
| 注册服务端入口与每刻回调后，重新执行同一命令 | 两个必需用例均通过，其中 MineBot 用例 1 个。Gradle 报告 `BUILD SUCCESSFUL in 20s` |
| 完整清理、构建及 GameTest | 两个必需用例再次通过，`BUILD SUCCESSFUL in 19s`。根项目与 admin 的 JUnit 任务均显示 `NO-SOURCE`，T01 的可执行测试属于 GameTest |
| 校验失败路径 | 离线将预期 Carpet 校验值覆盖为 64 个零后，任务以 `Carpet SHA-256 mismatch` 失败；恢复锁定值后通过 |
| 正式包 | `minebot.jar` 的 SHA-256 为 `efc888bfdbd74d61a7912437950d30ee26d53b9725ecfc2d667f0e5a833ef8bd`。包内含 6 个生产 class、MIT 许可与服务端描述符，入口仅有 `dev.minebot.MineBot` |

GameTest 首次创建目录时，Minecraft 记录 `Failed to load eula.txt`，随后 Fabric 测试运行器启动并写出 XML。Gradle 9.9.4 提示部分构建 API 将在 10 移除。此轮仅验证所列固定版本。
