# MineBot 第三方组件和校验值

MineBot 的客户端、世界端、共享协议和独立设置工具采用 [MIT 许可](LICENSE)。各目标的模组 JAR 中为 `LICENSE-minebot`，管理工具 ZIP 中为 `minebot-admin/LICENSE`。Minecraft 和第三方组件各自保留其许可。MineBot 为独立社区项目，与 Mojang 或 Microsoft 无隶属关系。

## 随管理工具分发

[Google Gson 2.15.0](https://github.com/google/gson/tree/gson-parent-2.15.0) 由 Google 开发，采用 [Apache License 2.0](admin/licenses/gson-LICENSE.txt)。管理工具 ZIP 保留原始 `minebot-admin/lib/gson-2.15.0.jar` 和 `minebot-admin/licenses/gson-LICENSE.txt`。JAR 的 SHA-256 为 `96d3dd843dc2911de01cdabcd50064cb9e860353102a0a78c96fd833d396fc7d`。客户端和世界端模组使用游戏提供的 Gson。

## 由测试服另行准备

下表仅列出 Java 25、Minecraft 26.4 的[构建基线](docs/testing/baseline.md)和[独立服记录](docs/testing/dedicated.md)所用的原始下载文件。其他版本请查[兼容范围](docs/testing/fabric-versions.md)，按 [`gradle/targets/`](gradle/targets/) 下对应的 `<版本>.properties` 核对 Loader、Fabric API 和 Carpet 的版本与 SHA-256。启动器加载 Loader，无需把 Loader 放进 `mods`。下列组件均不随 MineBot 发行包分发。

| 文件 | 版本及条款 | SHA-256 |
| --- | --- | --- |
| Minecraft Java 服务端 | 26.4 · [Minecraft EULA](https://www.minecraft.net/eula) | `1b7108022d738aa558ae4834cc361f9fc0082f63b9d4962f21b191866e62465d` |
| [Fabric 服务端启动器](https://fabricmc.net/use/server/) | Fabric Installer 2.0.1，内置选择 Minecraft 26.4 和 Loader 0.20.1 | `0abccb63b8da78d517ab06010790988e6d95f5a2b1f22fbca6c91fd2337f09ab` |
| Fabric Loader | 0.20.1 · Apache-2.0，见上游 JAR 的 `LICENSE_fabric-loader` | `d0c5a082e07410aaff9de7ab196aa6b4236002870f9ba3ad5c1260fcce5110ad` |
| [Fabric API](https://github.com/FabricMC/fabric-api/releases/tag/0.169.4%2B26.4) | 0.169.4+26.4 · [Apache-2.0](https://github.com/FabricMC/fabric-api/blob/0.169.4%2B26.4/LICENSE) | `789eaeb483dc47eb26946550e3df675c44051d92f7c5d1658a585e9c5fcc29a7` |
| [Fabric Carpet](https://github.com/gnembon/fabric-carpet/releases/tag/v26.4.1) | 26.4.1+v261219 · [MIT](https://github.com/gnembon/fabric-carpet/blob/v26.4.1/LICENSE) | `52e418c67dbc2170f9775cb9ca1a2570177f45876b3e53a54485f26fdcdadfbc` |

[26.4 独立服扩展组合](docs/testing/dedicated.md)另记录 Lithium 0.27.1+mc26.4 和 Essential Commands 0.43.0-mc26.4 的来源、哈希与测试范围。这两个模组仅用于兼容性测试，基础安装可跳过。模型服务与自选皮肤也可跳过，未附带账号、密钥或皮肤图片。

## 构建和测试

源码仓库含 [Gradle Wrapper 9.9.4](https://github.com/gradle/gradle/tree/v9.9.4/gradle/wrapper)。启动脚本保留 Apache License 2.0 声明，完整许可在 `gradle/wrapper/gradle-wrapper.jar` 的 `META-INF/LICENSE` 中。构建使用 Gradle 9.9.4 bin、Fabric Loom 1.20.2 和 JUnit Jupiter 5.13.4（EPL-2.0）。Wrapper、Gradle 和 Loom 的 SHA-256 见[构建基线](docs/testing/baseline.md)。1.21.11 的构建还使用 Mojang 官方映射和 Fabric Intermediary 进行重映射，校验值见[目标锁文件](gradle/targets/1.21.11.properties)。构建工具、游戏和映射文件均不随包分发。

[当前两份产物的校验方法](docs/ops/release-checklist.md) · [独立服安装](docs/ops/install.md)
