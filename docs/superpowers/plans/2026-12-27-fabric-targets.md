# MineBot Fabric 多版本 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 保留 26.4 的使用体验和保护规则，按 26.4.1、1.21.11、26.3、26.2、26.1.2 的顺序逐版生成独立成品，清楚列出可用范围。只给玩家的 26.4 Fabric 实例安装。

**Architecture:** 世界端管理生存伙伴，客户端只展示和发令。共享安全策略、指令、模型与任务代码。每个目标有独立依赖锁、输出和实际测试记录。仅在已证实的 API 差异处引入小型适配层。默认目标 26.4 保留现有构建和管理工具路径。

**Tech Stack:** Gradle 9.9.4、Loom 1.20.2、Fabric Loader 0.20.1、构建 JDK 25、26.x 运行时 Java 25、1.21.11 运行时 Java 21。使用 [Loom 说明](https://docs.fabricmc.net/develop/loom/) 中的两种插件分别处理发行名称和重映射。

**Spec:** [单人生存、联机与多版本设计](../specs/2026-12-27-fabric-client-multiversion-design.md) 第 6–8 节，沿用 [26.4 C2 / C3](2026-12-27-c2-c3.md) 的行为和确认流程。

## Global Constraints

- 所有提交以 `MainBranch` 为准。对同一版本可并行处理互不重叠的文件，由一处依次运行 Gradle 与游戏。每次只验一个版本。每轮独立新建空白世界，最多两个。游戏测试目录 2 GiB，总新增构建、下载及测试文件上限 8 GiB。关闭后清除专属测试数据和缓存。
- 不读写用户存档，不使用玩家身份、真实模型服务或密钥，不接触运行中的服务器。内置服的开放切换使用测试连接或封闭的状态模拟。需要网络的临时空服只监听本机回环。独立服和单人授权规则不得互通。真人远程画面保留为单独验收。
- 不放松 Mixin、身份、存档、伤害、撤销和发行校验。没有通过构建与运行的包不分发。只分发本项目产物。不得提交游戏、Mojang 映射文件、临时实例和玩家数据。源代码和测试基于 `src/{main,test,clienttest,gametest}/java/dev/minebot/`。下文 `gradlew` 在 Windows 上用 `.\gradlew.bat`。
- 每个版本运行 `gradlew -Ptarget=版本 clean build :admin:test clientProbeJar runGameTest verifyDistribution --rerun-tasks`。以实际候选包分别运行主菜单、空世界、完整切档、挖掘搭桥、面板和模型、访客、独立服及基础性能测试。在汇总中注明额外模组、身份、画面及联机覆盖的限制。每次运行都检查结果而非只看命令退出。

## Review Focus

1. 默认构建必须选中 26.4。未知版本、错误依赖摘要和错误发布目录应在生成之前被拒绝。相邻版本不得复用之前生成的描述文件。
2. 核查最终发布的命名空间、注入签名、类和资源清单。重映射应分别验证原始生产类和最终发行字节。
3. 检查 Java 21 在无预览参数时可启动。嵌套命令、更换线程、抛异常后的权限、采矿归属、假人重生和原版动作必须隔离。
4. 每个目标验证不能在陌生世界访问房主面板或触发计费。每次旧回调、同名、换档和切换都重新核对身份与权限。
5. 独立记录各版证据。安装前复核新包、旧包和其他模组的摘要，保留旧版回退包和清单。

---

### Task 1: 26.x 构建选择与依赖隔离

**Files:** `build.gradle`、`gradle.properties`、`gradle/targets/*.properties`、两份 `fabric.mod.json` 模板和 `gametest/BootTest.java`。仅此任务控制 Gradle。生产和测试 API 先维持 26.4。任务 2 管理发行检查器。

- [ ] 以 `gradlew -Ptarget=invalid help` 和 `-Ptarget=26.4.1 processResources` 确认旧版不会拒绝错目标、元数据仍为 26.4。对照官方清单与文件哈希，依次启用实际在验的目标。
- [ ] 新建 `gradle/targets/<mc>.properties`。锁定 `minecraft`、`java`、`loader`、`api`、`carpet`、`carpetTag`、`carpetFile`（不含 jar 后缀的文件名）和相应 SHA-256。来源为 Fabric Maven 与 Carpet 的官方 GitHub release。校验原始依赖后使用，声明正确的仓库过滤和无中间执行副作用的任务。版本字符串仅允许白名单，不能直接作为未校验路径。
- [ ] 默认与显式 26.4 保留 `build/`，其他版本 `targets/<mc>/build/`，管理工具继续使用 `admin/build/`。向 test 和 verifyDistribution 传 `minebot.target`、`minebot.output`、`minebot.version`、`minebot.mod`（最终成品）、`minebot.devMod`（开发包）、`minebot.reference`（重映射复核包，若适用）系统属性。所有文件路径用绝对路径。模板用 `${version}`、`${minecraft}`、`${java}`、`${loader}`、`${api}`、`${carpet}`，资源处理、测试探针与启动版本断言同步。测试世界、标记和报告按目标隔离，跨目标保留同一把进程锁，不能复用旧报告。将版本断言传入 GameTest 进程。
- [ ] 分别验证默认、未知目标、26.4.1 描述和依赖摘要，要求两个包不会覆盖。提交。与 Task 2 合跑完整构建。控制端按 26.4.1 的独立实际场景复核并归档证据。

### Task 2: 每个发行包的独立校验

**Files:** `src/test/java/dev/minebot/release/{DistributionVerifier,DistributionTest}.java` 及同包助手。读取 Task 1 的属性和依赖锁。管理工具校验维持独立。

- [ ] 写测试，混入相邻目标的版本号、错误 Java 等级、非生产类、错误命名空间、篡改资源及同名类时都应拒绝。先运行 `gradlew test --tests "*DistributionTest"` 看见失败。
- [ ] 从受控目标和锁重新构造期望描述文件，校验两个入口、Mixin 名称、指定 Java 字节码、运行版本、官方命名空间、源路径、生产类字节、资源与许可证白名单，按目标白名单验证变体和共享源根，拒绝重名类，检查 `.gitignore` 未漏掉版本目录的 `world` 源文件，持续排除密钥、测试驱动、配置和额外目录。对重映射包验证开发包后再对独立参考转换比较类与资源、元数据，不能只比清单或类名。
- [ ] 运行默认与补丁版本的 `test verifyDistribution`，确认伪造产物会失败。独立提交。

### Task 3: Java 21 的动态调用范围

**Files:** `carpet/CarpetBody.java`、`command/LocalOrder.java`、`skill/MiningDrops.java`、`carpet/ActionDriver.java`以及公共调用范围助手与测试。仅在进入旧版阶段后开始。

- [ ] 新增嵌套、异常、未绑定、切换线程、内外层不同身份、二次发令和清理断言。用 `javac --release 21` 确认旧源码依赖预览功能。
- [ ] 只在旧版需要的范围使用显式上下文或不可继承、可嵌套、finally 恢复或删除的作用域变量。保留重生凭证、真实命令、交互和掉落归属约束。26.x 能保持现有实现则保留。禁止用全局布尔替代。
- [ ] 先用独立 Java 21 检查和 26.4 相关用例确认清理规则。旧版整体编译和回归留给 Task 5。按路径提交。

### Task 4: 1.21.11 运行链与生产名称

**Files:** `build.gradle`、`gradle/targets/1.21.11.properties`、必要的目标资源和 Task 2 的重映射检查器扩展。

- [ ] 记录切换前的不兼容证据。用官方 Mojang 映射、Intermediary、Loom remap 插件和对应 Carpet 发行包。核对 JAR、映射和依赖版本。JDK 25 编译和运行发行检查，游戏主类、探针和游戏测试以 `--release 21` 编译。
- [ ] 配置期需要的已验输入放在独立缓存中，避免被 `clean` 删除。映射锁必须核对输入。单测编译和发行检查使用 JDK 25，游戏测试和实际发行包使用 Java 21 无预览参数启动。已核验原始输入才交给 Loom。开发包单独保存。发行包、独立参考包、隔离测试驱动分别重映射，探针不进生产。使用该版的 Mixin 配置。审查对 MC 私有字段和 Carpet 覆盖方法的反射、描述符和注入点，不改弱默认注入次数。与 Task 2 校验参数相符。测试与发行校验显式依赖开发包、正式包与独立参考包的生成任务并声明输入。
- [ ] 依次检查 `compileJava`、`compileGametestJava`、`compileClientProbeJava` 的实际错误，交给 Task 5 分工处理。提交旧版依赖与构建接线。Task 5 修复所有编译差异后再执行全量校验。

### Task 5: 1.21.11 的世界端与客户端差异

**Files:** `src/main/java/dev/minebot/{bot,carpet,client,command,display,mixin,panel,skill,world}`、对应测试、必要的版本适配源根 `src/targets/<组名>/`。以 Task 4 的编译报告分配世界端、客户端、测试三个独立文件组。

- [ ] 按真实编译错误与游戏字节码核对实体登录、名字缓存、玩家存取、死亡复活、挖掘掉落、权限、指令来源、切换和工作区域。检查所有 17 个通用与 2 个客户端 Mixin 的真实描述符。新增回归断言，确认旧版无法直接使用的差异。
- [ ] 复用相同语义的调用，把真实不同的接口放在小型目标专用实现。客户端验证网络协商、名字和状态绘制、屏幕布局、按键、掩码输入和确认授权。测试驱动仅放测试根。测试反射不能依赖只在开发环境可见的游戏名称。单独编译每个文件组并提交。
- [ ] 验证冷缓存和切回重建，检查冒充重映射包的开发包必被拒绝。先跑完整构建与 GameTest，核对本次报告含版本启动断言且无失败，再用 Java 21 启动最终包，在本机临时实例进行各项场景。重启复检存档、物品和独立服。切回 26.4 验证不会带入另一套名称或类。阻断实际运行的问题单独修复、复验。

### Task 6: 26.3、26.2 和 26.1.2

**Files:** 各自的 `gradle/targets/<mc>.properties`、必要的适配源与目标选择、测试及验证器。

- [ ] 一次选择一个目标。按 26.3、26.2、26.1.2 的顺序记录接入前的拒绝结果、官方依赖与摘要，确认其 Java 25 构建模式。遇到两个兼容目标共享同一接口时复用同一小型实现。
- [ ] 对当前目标核查描述符，覆盖测试差异再实施。与 Task 5 采用相同的分工和注入要求。不允许通过跳过测试、忽略注入失败或拿其他版本的 JAR 改名通过。
- [ ] 对每个目标独立跑完整验证命令和游戏，记录通过、失败、限制、SHA-256 和原始提交，独立提交。回收本版测试目录后再启动下一版。

### Task 7: 公布可验证的兼容范围和安装

**Files:** `README.md`、`docs/testing/fabric-versions.md`、`docs/testing/client-26.4.md` 及现行安装、构建说明。仅在本机的输出目录保留可交付 JAR、校验值、回退包与清单。

- [ ] 在最终源码上逐版核对生产包。确认版本错配提示、命名、许可证和两端入口。重新编译默认目标，核对早期通过游戏验收的摘要。生产包有变化就重测受影响场景。将测试结果和限制逐列列出。按实际 Java、Gson、Fabric、Carpet 与保护差异评估 1.21.1、1.20.1，作为候选单列。
- [ ] 复核文档链接、产物摘要、状态、临时目录和 Git 差异，按路径提交。完成整体验收与复审，推送并核实远端 `MainBranch`。不生成新的分支或发布未经验证的 JAR。
- [ ] 只替换已核对的 HMCL 26.4 旧版 MineBot。先确认没有运行该客户端，保留旧文件备份，按摘要复查其他模组完全未变。清理专用缓存、测试实例、探针和生成物，列明剩余文件大小与还需真人核验的内容。
