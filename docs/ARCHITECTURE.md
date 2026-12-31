# Kite · 基于 mihomo 的 Android 代理客户端 — 架构设计

> 版本：v0.1（设计稿，待确认）　日期：2026-12-29
> 目标设备：华为 P70 Pro（HarmonyOS 4.2，底层兼容 Android 12 / API 31），同时兼容 Android 10+（API 29+）
> 本文只做设计，不含业务代码；确认后按 §9 的阶段逐步交付完整可运行代码。

---

## 0. 一页速览

**一句话**：Kotlin + Compose 的薄客户端，把 mihomo 内核编译成 `libclash.aar` 直接打进 APK；App 用 `VpnService` 建 TUN 并把 fd 交给内核，其余（协议、规则、DNS、分流）全部由 mihomo 完成；App 只负责 UI、订阅解析、配置生成、加密存储、保活。

```
┌─────────────────────────────────────────────────────────────────┐
│  UI 层（Jetpack Compose + Material 3）                           │
│  首页 · 节点 · 订阅 · 设置 · 日志 · 扫码                          │
└───────────────┬─────────────────────────────┬───────────────────┘
                │ StateFlow / ViewModel        │
┌───────────────▼───────────────┐  ┌──────────▼───────────────────┐
│  domain / data 层              │  │  service 层（KiteVpnService） │
│  订阅解析 · 配置生成 · 加密存储   │  │  VpnService + TUN + 通知栏    │
│  Room · DataStore · Keystore   │  │  TileService · 保活引导       │
└───────────────┬───────────────┘  └──────────┬───────────────────┘
                │ 生成 runtime/config.yaml     │ establish() → fd
┌───────────────▼─────────────────────────────▼───────────────────┐
│  core 层：MihomoEngine（gomobile AAR）+ ClashApiClient（REST/WS） │
└───────────────┬─────────────────────────────────────────────────┘
                │ JNI（同进程）
┌───────────────▼─────────────────────────────────────────────────┐
│  native/core：Go 薄封装 → libclash.so（mihomo 内核）              │
│  协议：VLESS+Reality/Vision/Encryption · VMess · Trojan · SS/SS2022│
│        Hysteria2 · TUIC v5 · AnyTLS · WireGuard · ShadowTLS …    │
└─────────────────────────────────────────────────────────────────┘
```

**技术栈**：Kotlin 2.2 · Compose BOM + Material 3 · Navigation Compose · ViewModel/StateFlow · Room · DataStore · OkHttp 5 · kotlinx.serialization · SnakeYAML · ZXing core + CameraX · WorkManager · Go 1.24 + gomobile + mihomo v1.19.x · NDK r27 · minSdk 29 / targetSdk 35 / 只打包 arm64-v8a。

**分 8 个阶段交付**（§9）：阶段 0 先打通"内核能编译、能接管流量"这一唯一高风险点，再往上堆功能。

**需要你确认的 5 件事**见 §12，回复"按默认"即按推荐项开工。

---

## 0.5 先弄懂 6 个词（给"会一点"的同学）

| 词 | 白话解释 |
|---|---|
| **VpnService** | Android 给 App 的一个系统服务基类。继承它并调用 `Builder.establish()`，系统会创建一个虚拟网卡（TUN），所有 App 的流量会被"塞"进这块网卡；你的 App 从网卡读出 IP 包，转发给代理服务器，再把回包写回去。不需要 root，但首次会弹系统"VPN 连接请求"授权框。 |
| **TUN 与 fd** | TUN 是系统给的虚拟网卡，`establish()` 返回一个 `ParcelFileDescriptor`，里面的 `fd`（文件描述符，一个整数）就是读写这块网卡的"句柄"。内核要接管流量，只需要这个整数。 |
| **fd 注入** | 我们的内核（mihomo）跑在 App 同一个进程里（JNI），所以 Kotlin 拿到的 fd 对内核同样有效。做法：把 fd 写进内核配置 `tun.file-descriptor: <fd>`，内核启动时直接用这块网卡，不再自己创建。 |
| **回环与 protect** | 内核连代理服务器时也要发数据包；如果这条连接又被自己的 TUN 抓回来，就死循环了。标准解法是 `VpnService.protect(fd)`：Go 侧通过 mihomo 的 `dialer.DefaultSocketHook` 拿到 `syscall.RawConn` 的 fd，回调 Kotlin 的 `protect(fd)` 让内核出站 socket 绕过 TUN；本 App **不**调用 `addDisallowedApplication`。模拟器实测证明 `addDisallowedApplication` 无法替代 protect，且会让启动前 Geo 预取在 TUN 建立后 DNS 超时（预取必须挪到 `establish()` 之前）。 |
| **fake-ip** | 内核内置 DNS 收到 `example.com` 的查询后，不返回真实 IP，而是返回一个假 IP（`198.18.x.x`），并记下"这个假 IP 对应哪个域名"。App 连假 IP → 流量进 TUN → 内核反查出域名 → 按域名匹配规则 → 走代理或直连。好处：规则能按域名生效，且 DNS 查询被内核统一接管，不会泄漏给运营商。 |
| **gomobile** | Go 官方工具，把 Go 代码编译成 Android 的 `.aar`（含 `libclash.so` + Java 类）。Kotlin 里像调普通 Java 类一样调 Go 函数，比手写 JNI 省事。 |

---

## 1. 参考项目分析

### 1.1 MetaCubeX/mihomo（内核，GPL-3.0）

**架构**：Go 单体内核，分层清晰：

- `adapter/outbound/*`：每种协议一个 `ProxyAdapter` 实现（VLESS、VMess、Trojan、SS、Hysteria2、TUIC、AnyTLS、WireGuard…），统一接口 `DialContext / ListenPacketContext / SupportUOT`，所以上层分流完全不关心协议差异。
- `tunnel/`：全局转发入口，负责连接匹配、规则、代理组、连接追踪。
- `listener/`：入站监听（mixed/http/socks/tun…），TUN 用 `sing-tun` 库。
- `component/`：DNS（fake-ip 在此）、dialer、geodata、规则集。
- `hub/executor`：`ApplyConfig` 热加载配置、`Shutdown` 停止；`hub/route`：REST 控制面。
- `common/convert`：把 `vless:// vmess:// trojan:// ss:// hysteria2:// tuic:// anytls://` 等 URI 订阅转成内部配置——**我们的解析器思路可以直接对照它**。
- `mobile` / Android 分支：CMFA 使用 `Clash.Meta` 仓库的 `android-real` 分支（主分支 + `android-open` 的 Android 补丁）。

**值得借鉴**：
1. **控制面与数据面分离**：内核自带 REST/WebSocket API（`/proxies`、`/traffic`、`/logs`、`/configs`、`/connections`），客户端不用自己造 IPC，UI 只要连本地 API。
2. **TUN 用 fd 注入**：`LC.Tun` 有 `FileDescriptor` 字段（配置项 `tun.file-descriptor`），FlClash、CMFA 都靠它把 `VpnService` 的 fd 交给内核，`auto-route` / `auto-detect-interface` 关掉，路由交给 Android。
3. **配置即接口**：`runtime/config.yaml` 一份文件决定一切，客户端只做"合并 + 覆写"，排错直观（日志里能直接看到最终配置）。
4. **代理组由内核维护**：`url-test` / `fallback` / `load-balance` 自动测速选节点，客户端只展示，不用自己轮询。

**不借鉴**：不 fork 整个内核做二次开发，不碰协议实现——我们只写一层 ~100 行的 Go 封装。

### 1.2 Clash Meta for Android（CMFA，GPL-3.0）

**架构**（仓库顶层模块）：

- `app/`：UI（传统 View + Fragment）
- `service/`：`TunService`（继承 VpnService）建 TUN → `Clash.startTun(fd)` → Go 侧 `native/tun/tun.go` → `sing_tun.New` 监听；`TunModule` 通过 JNI 回调 `VpnService.protect(fd)`；另有 `ServiceStore` 存服务状态
- `core/`：内核封装（`core/src/main/golang/native/...`）+ 数据层
- `design/`、`common/`、`hideapi/`

**值得借鉴**：
1. `VpnService` 只管"建网卡 + 生命周期"，内核只管"转发"，中间只有 `startTun(fd)` 一个接口。
2. TUN 参数（v1.0.3 模拟器实测校准）：网关 `198.18.0.1/30`、DNS `198.18.0.2`、MTU 9000、栈 `mixed`；内核必须用 `-tags "cmfa with_gvisor"` 编译。
3. 服务状态放独立存储，进程被杀后重建能恢复"上次是否在连接"。
4. 配置覆写（Override）机制：用户配置 + 覆写片段合并后再交给内核。
5. 通知栏、快捷开关（TileService）、定时更新订阅（WorkManager）都做得很完整。

**不借鉴**：UI 技术栈偏老（View/Fragment），我们直接上 Compose；`hideapi` 模块（反射隐藏 API）我们用不到。

### 1.3 FlClash（Flutter，GPL-3.0）

**架构**：`lib/`（Flutter 业务）+ `android/`（Kotlin 壳：`ProxyService`/VpnService）+ `core`（Go：mihomo + 自写 `core/tun/tun.go`，c-shared 编成 `libclash.so`，Dart 用 `dart:ffi` 调）；Go 侧通过 `TunInterface` 接口回调 Kotlin 的 `protect(fd)`。

**值得借鉴**：
1. **UI 与内核解耦得最干净**：UI 只读状态 + 调 API，内核是独立库。
2. 首页信息密度与视觉（连接大按钮、当前节点卡、实时速率、模式切换）——正好是你要的 Shadowrocket 风格。
3. 设置项组织：网络（TUN/栈/DNS）、分应用、覆写脚本、备份。
4. 订阅 + 覆写（override）+ 代理组展示的完整交互。
5. 多平台共用一份 Go core 的思路，验证了"mihomo 可以编成 .so 在 Android 上跑"。

**不借鉴**：Flutter 双栈（我们只要原生 Kotlin）；Dart FFI 的复杂度。

### 1.4 v2rayNG（Kotlin，GPL-3.0）

**架构**：Kotlin + `libv2ray.aar`（gomobile 编译 v2ray/Xray core）+ `libtun2socks.so`（hevent）。`V2RayVpnService` 建 TUN 后启动 tun2socks 把 TUN 流量转给内核监听的本地 SOCKS 端口；`V2RayServiceManager` 管进程与通知。

**值得借鉴**：
1. **订阅管理**：订阅链接、User-Agent、`subscription-userinfo` 流量/到期解析、分组。
2. 延迟测试（真连接延迟 + tcping 两档）、批量测速排序。
3. 分应用代理（白名单/黑名单）、二维码导入/分享、配置复制。
4. 极简首页 + 底部操作栏，操作路径短。

**不借鉴**：tun2socks 中转多一层（mihomo 原生 TUN 不需要）；UI 是传统 View。

### 1.5 NekoBox for Android（sing-box，GPL-3.0）

**架构**：Kotlin UI + `libbox.aar`（sing-box 官方 gomobile 库），`VpnService` 把 fd 交给 libbox，`PlatformInterface` 回调 `protect`；配置模型是结构化 JSON（不是 YAML）。

**值得借鉴**：
1. **配置可视化编辑**：每个协议字段都有表单 + 校验，适合"会一点"的用户改节点。
2. 路由/DNS 设置做成可读的开关与列表，而不是让用户写 YAML。
3. 节点/配置导入导出、链式代理、规则集管理的交互。
4. `PlatformInterface` 的设计（protect / 解析域名 / UID 查询）很干净。

**不借鉴**：sing-box 内核（你要 mihomo 的协议覆盖和规则生态）；JSON 配置模型（我们用 Clash YAML，订阅兼容性最好）。

### 1.6 对比与我们的取舍

| 维度 | mihomo | CMFA | FlClash | v2rayNG | NekoBox | **Kite** |
|---|---|---|---|---|---|---|
| 语言/UI | Go | Kotlin+View | Flutter | Kotlin+View | Kotlin+View | **Kotlin+Compose** |
| 内核形态 | — | AAR/JNI | .so+FFI | AAR+独立进程 | libbox AAR | **gomobile AAR（同进程）** |
| 配置模型 | YAML | YAML | YAML | JSON | JSON | **YAML** |
| 控制面 | REST/WS | REST/WS | REST/WS | 自有 API | libbox API | **REST/WS** |
| 协议覆盖 | 最全 | 最全 | 最全 | Xray 系 | sing-box 系 | **最全（跟 mihomo）** |
| 包体 | — | 中 | 大 | 小 | 中 | **中（~35–45MB）** |

**结论**：内核用 mihomo；架构骨架学 CMFA（VpnService + fd 注入 + 控制面）；UI 与信息架构学 FlClash/Shadowrocket；订阅与测速交互学 v2rayNG；配置编辑体验学 NekoBox。**不复制任何项目的源码**；唯一可能复用的 Android 补丁思路（TUN fd / protect）会在文件头注明来自 CMFA `android-open`（GPL-3.0），且整个项目按 GPL-3.0 发布。

---

## 2. 总体架构

### 2.1 分层

| 层 | 包 | 职责 | 依赖 |
|---|---|---|---|
| UI | `ui.*` | 页面、组件、主题、导航；只读 `UiState`、只调 ViewModel | domain |
| ViewModel | `ui.*.*ViewModel` | 把仓库/服务状态映射成 UI 状态，处理用户动作 | data, service |
| 领域/数据 | `data.*` `parser.*` | 订阅解析、配置生成、Room/DataStore/Keystore、备份 | core |
| 服务 | `service.*` | `KiteVpnService`（VpnService + 前台服务）、`VpnController`（状态机）、通知、Tile、保活引导 | core, data |
| 内核桥 | `core.*` | `MihomoEngine`（gomobile）、`ClashApiClient`（REST/WS）、`ConfigBuilder` | native |
| 原生 | `native/core` | Go 薄封装 + mihomo | — |

依赖方向严格单向：`ui → data → core → native`，`service` 与 `data` 平级，通过 `VpnController` 的单例状态被 UI 观察。

### 2.2 四条关键流程

**A. 点击"连接"**

```
HomeViewModel.toggle()
  → VpnController.connect(profileId)
      1. 若未授权：KiteVpnService.prepare() 弹系统授权
      2. 读 profile（Keystore 解密原文）+ 设置
      3. ConfigBuilder.build(profile, settings, fd=待定) → runtime/config.yaml
         （此时先不带 fd，或用占位符；见下）
      4. 启动前台服务 → KiteVpnService.onStartCommand
      5. VpnService.Builder.establish() → pfd → fd = pfd.detachFd()
      6. ConfigBuilder.patchFd(fd) 写入 tun.file-descriptor → 重写 runtime/config.yaml
      7. MihomoEngine.start(homeDir, configPath)   ← JNI，同进程
      8. 轮询 GET /version 就绪 → 状态置 Connected
      9. 启动 /traffic、/logs WebSocket 采集
```

> 说明：fd 只有 `establish()` 之后才有，所以配置生成分两步（先生成、再补 fd），或者由 `ConfigBuilder` 接受 `fd` 参数在 establish 之后一次性生成。实现上采用后者：`establish()` → `fd` → `ConfigBuilder.build(..., fd)` → `start`。顺序必须是先建 TUN 再生成配置，否则 fd 未知。

**B. 断开**

```
VpnController.disconnect()
  → MihomoEngine.stop()（内核关闭 listener、关闭 TUN）
  → 停止 WS 采集
  → 关闭 pfd（若内核未关闭）
  → stopForeground + stopSelf
  → 状态置 Disconnected，写回"上次连接状态 = false"
```

**C. 切换模式（规则/全局/直连）**

```
PATCH /configs  {"mode":"rule|global|direct"}   ← 热切换，不重连
```

**D. 更新订阅 / 换节点**

```
更新订阅：拉取 → 解析 → 加密入库 → 若正在使用该订阅：
           优先 PUT /configs?force=true 热重载；失败则 disconnect → connect
换节点：   PUT /proxies/{组名}  {"name":"节点名"}   ← 内核持久化到 cache.db（store-selected: true）
测速：     GET /proxies/{name}/delay?timeout=5000&url=...  并发 8，结果只存内存
```

### 2.3 进程与线程

- **单进程**：UI、Service、Go 内核同进程。内核在 Go 自己的线程池里跑，不阻塞主线程。
- **JNI 调用**（start/stop）放 `Dispatchers.IO` 的协程里，避免 ANR。
- **WS 采集**（traffic/logs）用 OkHttp 的独立线程，协程 `callbackFlow` 包装成 `Flow`。
- **WorkManager** 默认进程内执行；订阅更新任务只做网络 + 写库，不碰内核（重载交给 `VpnController`）。

---

## 3. 技术选型

| 层 | 选型 | 理由 |
|---|---|---|
| 语言 | Kotlin 2.2.x | 官方推荐，Compose 必需 |
| UI | Jetpack Compose + Material 3 + Navigation Compose | 你指定；M3 组件齐全，深色/动态色现成 |
| 状态 | ViewModel + StateFlow + `collectAsStateWithLifecycle` | 官方架构，学习成本低 |
| 存储 | Room 2.8（结构化数据）+ DataStore Preferences（设置） | 成熟；Room 编译期校验 SQL |
| 敏感数据 | Android Keystore（AES-256-GCM） | 密钥不出 TEE/StrongBox，root 外无法提取 |
| 网络 | OkHttp 5 + kotlinx.serialization | 订阅拉取 + 调内核 REST/WS |
| YAML | SnakeYAML 2.x（`SafeConstructor`） | 读用户配置成 Map 再合并；安全构造器防任意对象反序列化 |
| 二维码 | ZXing core 3.5 + CameraX | **纯 Java，不依赖 GMS**（华为必需）；ML Kit 的 GMS 版在华为上不可用 |
| 定时 | WorkManager 2.10 | 周期任务最小 15 分钟，系统托管，杀进程后仍会调度 |
| 内核 | mihomo v1.19.x + gomobile → `libclash.aar` | 协议最全、规则生态最好；见 §5.1 方案对比 |
| 构建 | AGP 8.13 / Gradle 8.14 / JDK 17 / NDK r27 / Go 1.24 | 均为当前稳定组合，CI 里锁定 |
| SDK | minSdk 29（Android 10）/ targetSdk 35 / compileSdk 35 | 覆盖华为 HarmonyOS 4.2（API 31 底层）；若真机异常可把 targetSdk 降到 34 |

> 版本号在 `gradle/libs.versions.toml` 里统一锁定，实施时以当时最新稳定版为准，不写死在代码里。

---

## 4. 项目目录结构

单 Gradle 模块（`app`）+ 一个 Go 子目录（`native/core`）。对"会一点"的水平，单模块最省心：不用理解多模块依赖、编译快、报错好找。包按职责分，后期要拆模块也容易。

```
kite/
├─ settings.gradle.kts
├─ build.gradle.kts
├─ gradle.properties
├─ gradle/libs.versions.toml              # 版本目录（所有依赖版本唯一来源）
├─ gradlew / gradlew.bat / gradle/wrapper/
├─ .gitignore
├─ LICENSE                                # GPL-3.0
├─ README.md
│
├─ .github/workflows/
│  ├─ build-core.yml                      # 编译 mihomo → libclash.aar（可手动触发，产物上传/缓存）
│  └─ build-apk.yml                       # 编内核 + 编 APK + 签名 + 发布 Release
│
├─ docs/
│  ├─ ARCHITECTURE.md                     # 本文
│  ├─ BUILD.md                            # 本地/CI 构建、签名、无电脑出包步骤
│  └─ HARMONYOS.md                        # 华为适配与保活实测记录
│
├─ native/core/                           # Go 薄封装（gomobile bind 的输入）
│  ├─ go.mod / go.sum                     # 依赖 github.com/metacubex/mihomo
│  ├─ kitecore.go                         # Start / Stop / Version / SetProtector
│  ├─ log.go                              # 内核日志回调到 Kotlin
│  └─ README.md                           # 编译命令说明
│
└─ app/
   ├─ build.gradle.kts                    # 依赖、ABI 过滤、签名、release 混淆
   ├─ proguard-rules.pro
   └─ src/
      ├─ main/
      │  ├─ AndroidManifest.xml
      │  ├─ assets/
      │  │  ├─ geoip.metadb               # 内置 GeoIP（离线可用）
      │  │  ├─ geosite.dat                # 内置 GeoSite
      │  │  └─ default-rules.yaml         # 默认规则模板（国内直连）
      │  ├─ libs/libclash.aar             # CI 产出，不入库（.gitignore）
      │  ├─ res/
      │  │  ├─ values/strings.xml         # 默认中文
      │  │  ├─ values/colors.xml
      │  │  ├─ values/themes.xml
      │  │  ├─ values-en/strings.xml      # 英文（可选）
      │  │  ├─ xml/network_security_config.xml   # 禁止明文、只信任系统 CA
      │  │  ├─ drawable/ic_launcher_*.xml
      │  │  └─ mipmap-*/ic_launcher.*
      │  └─ java/com/kite/proxy/
      │     ├─ KiteApp.kt                 # Application：初始化通知渠道、日志、WorkManager
      │     ├─ MainActivity.kt            # 单 Activity + Compose
      │     │
      │     ├─ ui/
      │     │  ├─ theme/                  # Color.kt Theme.kt Type.kt Shape.kt
      │     │  ├─ navigation/             # KiteNavHost.kt Routes.kt
      │     │  ├─ components/             # ConnectButton / NodeCard / ModeSelector /
      │     │  │                          # SpeedChart / TrafficBar / QrScannerView / SettingItem
      │     │  ├─ home/                   # HomeScreen.kt HomeViewModel.kt HomeUiState.kt
      │     │  ├─ nodes/                  # NodesScreen.kt NodesViewModel.kt
      │     │  ├─ profiles/               # ProfilesScreen.kt ProfilesViewModel.kt
      │     │  │                          # ImportSheet.kt QrScanScreen.kt
      │     │  ├─ logs/                   # LogsScreen.kt LogsViewModel.kt
      │     │  └─ settings/               # SettingsScreen.kt SettingsViewModel.kt
      │     │                             # AppProxyScreen.kt DnsScreen.kt BackupScreen.kt
      │     │
      │     ├─ service/
      │     │  ├─ KiteVpnService.kt       # VpnService + 前台服务 + 建 TUN
      │     │  ├─ VpnController.kt        # 单例状态机：Disconnected/Connecting/Connected/Disconnecting
      │     │  ├─ VpnState.kt             # sealed class + ConnectedInfo(节点/模式/时长/速率)
      │     │  ├─ NotificationHelper.kt   # 常驻通知、通知渠道、动作按钮
      │     │  ├─ KiteTileService.kt      # 快捷开关
      │     │  └─ KeepAliveHelper.kt      # 电池优化/华为启动管理引导
      │     │
      │     ├─ core/
      │     │  ├─ MihomoEngine.kt         # gomobile 生成类的薄封装（start/stop/version）
      │     │  ├─ ClashApiClient.kt       # REST + WS（OkHttp）
      │     │  ├─ ConfigBuilder.kt        # 用户配置 + 覆写 → runtime/config.yaml
      │     │  ├─ DefaultConfig.kt        # 默认 DNS/fake-ip/TUN/规则片段
      │     │  └─ CoreModels.kt           # /proxies /configs /traffic /logs 的 DTO
      │     │
      │     ├─ parser/
      │     │  ├─ UriParser.kt            # vless/vmess/trojan/ss/ssr/hysteria2/tuic/anytls → Map
      │     │  ├─ ClashYamlParser.kt      # YAML → Profile 元数据（节点名/类型/分组）
      │     │  ├─ SubscriptionParser.kt   # 内容嗅探（YAML / base64 URI 列表 / 单条 URI）
      │     │  ├─ SubscriptionFetcher.kt  # OkHttp 拉取 + User-Agent + userinfo 解析
      │     │  └─ QrPayload.kt            # 二维码内容 → 交给 SubscriptionParser
      │     │
      │     ├─ data/
      │     │  ├─ db/                     # AppDatabase ProfileEntity ProfileDao TrafficDao
      │     │  ├─ prefs/                  # SettingsStore（DataStore）
      │     │  ├─ crypto/                 # KeystoreCipher EncryptedBlob
      │     │  ├─ repo/                   # ProfileRepository SettingsRepository TrafficRepository
      │     │  └─ backup/                 # BackupManager（加密 zip 导出/导入）
      │     │
      │     ├─ work/
      │     │  └─ SubscriptionUpdateWorker.kt
      │     │
      │     └─ util/
      │        ├─ Formatters.kt           # 字节/速率/时长/延迟格式化
      │        ├─ NetworkUtils.kt         # 网络状态、当前网络类型
      │        ├─ HuaweiCompat.kt         # 华为启动管理页跳转、机型判断
      │        └─ FileLogger.kt           # 文件诊断日志（华为 logcat 不可见时用）
      │
      └─ test/                            # 单元测试（解析器、ConfigBuilder、格式化）
         └─ java/com/kite/proxy/...
```

---

## 5. 关键设计

### 5.1 内核集成（唯一高风险点，阶段 0 先验证）

**三条路线对比**

| 方案 | 做法 | 优点 | 缺点 | 结论 |
|---|---|---|---|---|
| **A. gomobile AAR（同进程）** | `gomobile bind -target=android/arm64` 把 `native/core` 编成 `libclash.aar`，Kotlin 直接调 | 最简单；fd 同进程直接可用；无进程通信 | 需要 Go + NDK 环境；gomobile 对 mihomo 的编译兼容性要实测 | **主路线** |
| B. c-shared + 手写 JNI | `go build -buildmode=c-shared` 出 `libclash.so`，自己写 C 桥 | 产物更小、可控 | 要写 JNI（含回调），工作量大 | 备选（A 编不过时） |
| C. 预编译二进制子进程 | mihomo 官方二进制放 APK，`VpnService` 建 TUN 后经 native launcher 把 fd 传给子进程 | 不依赖 gomobile | Android 10+ 不能直接 exec 私有目录；`ProcessBuilder` 会关掉 fd，必须写 native launcher 或 socketpair 传 fd；要处理 protect 回传 | 不推荐（复杂度最高） |

**方案 A 的 Go 封装（`native/core/kitecore.go`，约 100 行）**

```go
package kitecore

import (
    "github.com/metacubex/mihomo/constant"
    "github.com/metacubex/mihomo/hub/executor"
    "github.com/metacubex/mihomo/log"
)

// Start 加载配置并启动内核；TUN 的 fd 已写在 configPath 的 tun.file-descriptor 里
func Start(homeDir, configPath string) error {
    constant.SetHomeDir(homeDir)                 // 工作目录：geo 数据、cache.db、日志
    cfg, err := executor.ParseWithPath(configPath)
    if err != nil { return err }
    executor.ApplyConfig(cfg, true)              // 启动 listener（含 TUN）、规则、DNS
    return nil
}

// Stop 停止内核（关闭 listener、TUN、连接）
func Stop() { executor.Shutdown() }

// Version 返回内核版本号，用于"关于"页和就绪探测
func Version() string { return constant.Version }

// SetLogLevel 动态调日志级别（debug/info/warning/error）
func SetLogLevel(level string) { log.SetLevel(log.LevelFromString(level)) }
```

- **fd 注入**：不经过 Go 代码，直接写在 YAML 的 `tun.file-descriptor: <fd>`（mihomo 主仓库支持，FlClash/CMFA 同款用法）。所以 Kotlin 侧顺序是：`establish()` → 拿 fd → `ConfigBuilder.build(fd)` → `MihomoEngine.start()`。
- **protect**：Go 侧设置 `dialer.DefaultSocketHook`，每个内核出站 socket 在 `conn.Control` 中取 fd 并调用 gomobile 导出的 `SocketProtector.Protect(fd)` → `VpnService.protect(fd)`；Kotlin 侧不排除本 App。
- **就绪探测**：`start()` 返回后轮询 `GET /version`（200ms 间隔，最多 5s）；失败则读内核日志 + 文件日志，回滚上次可用配置。
- **日志**：Go 侧 `log.SetLogger` 把内核日志写到 `files/logs/core.log`（按天切分，最多 3 天），同时 `/logs` WS 供 UI 实时看。
- **降级路线**：若阶段 0 发现 gomobile 编不过（例如 mihomo 的 `//go:linkname` 或 CGO 依赖冲突），立刻切方案 B（c-shared + 约 150 行 JNI），接口保持不变（`MihomoEngine` 内部换实现），上层零改动。

**CI 构建内核（关键命令）**

```bash
# 环境：Go 1.24、Android NDK r27、ANDROID_NDK_HOME 已设置
go install golang.org/x/mobile/cmd/gomobile@latest
go install golang.org/x/mobile/cmd/gobind@latest
gomobile init
cd native/core
go mod tidy
gomobile bind -v \
  -target=android/arm64 -androidapi 29 \
  -ldflags="-s -w -extldflags=-Wl,-z,max-page-size=16384" \
  -o ../../app/libs/libclash.aar ./...
```

> `-Wl,-z,max-page-size=16384` 是为了兼容 Android 15+ 的 16KB 页大小设备（P70 Pro 不受影响，但一步到位）。

### 5.2 VpnService / TUN / 路由 / 分应用

```kotlin
// 参数取自 CMFA 的成熟默认值
val builder = Builder()
    .setSession("Kite")
    .setMtu(9000)
    .addAddress("198.18.0.1", 30)            // mihomo 强制从 fake-ip-range 派生此地址
    .addRoute("0.0.0.0", 0)                  // 接管全部 IPv4
    .addRoute("198.18.0.2", 32)              // 虚拟 DNS 的 /32 路由
    .addDnsServer("198.18.0.2")              // 指向内核 DNS（dns-hijack 接管）
    .setBlocking(false)
    .setMetered(false)                       // API 29+：不声明为计费网络
    // 不调用 addDisallowedApplication：出站回环由 dialer.DefaultSocketHook → protect(fd) 解决
if (settings.ipv6) {
    builder.addAddress("fdfe:dcba:9876::1", 126).addRoute("::", 0)
}
when (settings.appProxyMode) {
    ALLOW_LIST -> settings.allowedApps.forEach { builder.addAllowedApplication(it) }
    DENY_LIST  -> settings.deniedApps.forEach  { builder.addDisallowedApplication(it) }
    OFF -> Unit
}
val pfd = builder.establish() ?: error("VPN 授权被拒绝或已被其他 VPN 占用")
val fd = pfd.detachFd()                      // 交给内核；Kotlin 侧保留 pfd 引用用于停止时关闭
```

- **分应用**：Android 限制 `addAllowedApplication` 与 `addDisallowedApplication` 不能混用（会抛 `UnsupportedOperationException`）；所以两种模式互斥，且本 App 始终 disallow（白名单模式下本 App 不在名单，天然绕过；黑名单模式下显式 disallow）。
- **应用列表**：`PackageManager.getInstalledApplications` 需要 `QUERY_ALL_PACKAGES`（自用 APK 无商店限制）；列表页展示图标 + 名称，支持搜索，默认隐藏系统应用（可切换）。
- **IPv6**：默认开启双栈；若某些网络下异常，设置里可关（关闭后不添加 v6 路由，内核 `ipv6: false`）。
- **`setUnderlyingNetworks(null)`**：不调用，默认跟随系统当前网络；网络切换时内核自动重连。
- **断开顺序**：`MihomoEngine.stop()` → `pfd.close()` → `stopForeground` → `stopSelf`。保证 TUN 真正消失（验收时用 `ip addr show tun0` 确认）。

### 5.3 配置生成（`ConfigBuilder`）

**合并顺序**（后者覆盖前者）：

1. 内置默认片段（`DefaultConfig`：DNS/fake-ip、TUN、external-controller、profile 持久化）
2. 用户订阅原文（YAML 或 URI 列表转成的 YAML）
3. 用户设置（模式、IPv6、日志级别、自定义 DNS/规则）
4. 运行时参数（fd、随机 controller 端口 + secret）

**必须覆写的键**（防止订阅里的值破坏客户端行为）：

```yaml
mixed-port: 0
allow-lan: false
bind-address: 127.0.0.1
external-controller: 127.0.0.1:<随机端口>
secret: "<随机 32 字节 hex>"
mode: rule
log-level: info
ipv6: false
unified-delay: true
tcp-concurrent: true
find-process-mode: off
profile:
  store-selected: true
  store-fake-ip: true
tun:
  enable: true
  stack: mixed
  auto-route: false            # 路由由 Android VpnService 管
  auto-detect-interface: false
  dns-hijack: ["any:53", "tcp://any:53"]
  file-descriptor: <fd>
  mtu: 9000
  inet4-address: ["198.18.0.1/30"]  # mihomo v1.19.32 实际会忽略并强制从 fake-ip-range 派生
  inet6-address: ["fdfe:dcba:9876::1/126"]   # 仅 ipv6 开启时
dns:
  enable: true
  listen: 0.0.0.0:1053
  ipv6: false
  enhanced-mode: fake-ip
  fake-ip-range: 198.18.0.1/16
  fake-ip-filter: ["*.lan", "*.local", "localhost.ptlogin2.qq.com", "+.msftconnecttest.com", "+.msftncsi.com", "+.ntp.org", "time.*.com", "ntp.*.com"]
  default-nameserver: [223.5.5.5, 119.29.29.29]
  nameserver: ["https://doh.pub/dns-query", "https://dns.alidns.com/dns-query"]
  proxy-server-nameserver: ["https://doh.pub/dns-query"]
```

**默认规则（国内直连）**：

```yaml
rules:
  - GEOIP,private,DIRECT,no-resolve
  - GEOSITE,private,DIRECT
  - GEOSITE,cn,DIRECT
  - GEOIP,cn,DIRECT
  - MATCH,🚀 节点选择
```

依赖 `geosite.dat` / `geoip.metadb`：APK 内置（约 10–15MB），首次启动解压到 `files/mihomo/`，`geox-url` 指向本地文件；设置里提供"在线更新 Geo 数据"（可选）。

**URI 列表转 YAML**（订阅是 base64 的 `vless://...` 时）：每个 URI 解析成一个 proxy Map，然后生成：

```yaml
proxies: [...]
proxy-groups:
  - {name: "🚀 节点选择", type: select, proxies: ["⚡ 自动选择", "DIRECT", <节点名...>]}
  - {name: "⚡ 自动选择", type: url-test, url: "https://www.gstatic.com/generate_204", interval: 300, tolerance: 50, proxies: [<节点名...>]}
rules: [默认规则]
```

**校验与回滚**：生成后先让 SnakeYAML 重新解析一遍（语法检查），再调内核 `ParseWithPath`；失败则保留上一份可用 `config.yaml` 并提示错误行号。每次连接保留 `config.yaml.bak`。

### 5.4 控制面（`ClashApiClient`）

| 用途 | 请求 | 说明 |
|---|---|---|
| 就绪/版本 | `GET /version` | 启动后探测 |
| 节点列表/当前选中 | `GET /proxies` | 取 `proxies` 与 `proxy-groups` 两组；节点类型、延迟在 `history` 里 |
| 单节点延迟 | `GET /proxies/{name}/delay?timeout=5000&url=<测速URL>` | 返回 `{"delay": 123}`；失败 504/503 |
| 整组延迟 | `GET /group/{name}/delay?...` | 自动选择组一键测速 |
| 切换节点 | `PUT /proxies/{group}` body `{"name":"节点"}` | 写入 `cache.db`，下次启动仍生效 |
| 读/改模式 | `GET /configs`、`PATCH /configs` `{"mode":"rule"}` | 热切换 |
| 热重载配置 | `PUT /configs?force=true` `{"path":"..."}` | 订阅更新后优先用；失败则重连 |
| 连接列表 | `GET /connections`、`DELETE /connections` | 可选展示（"连接"页） |
| 实时速率 | `WS /traffic` | 每秒 `{"up":..,"down":..}`（字节/秒） |
| 实时日志 | `WS /logs?level=info` | 每行 `{"type":"info","payload":"..."}` |
| 规则列表 | `GET /rules` | 规则页展示（可选） |

- 所有请求带 `Authorization: Bearer <secret>`，地址 `http://127.0.0.1:<port>`。
- 端口每次连接随机取 20000–29999；secret 随机 32 字节。只监听回环。
- WS 断线自动重连（指数退避，最多 5 次）；`stop()` 时主动取消。
- `ClashApiClient` 只暴露 `Flow` / 挂起函数，不持有 Android Context，方便单测。

### 5.5 订阅与链接解析管线

```
输入（订阅 URL / 剪贴板 / 二维码 / 文件 / 手动粘贴）
        │
        ▼
SubscriptionParser.sniff(text)
  ├─ 含 "proxies:" 或 "proxy-groups:" / 能解析为 YAML Map → CLASH_YAML
  ├─ 以 vless:// vmess:// trojan:// ss:// ssr:// hysteria2:// hy2:// hysteria:// tuic:// anytls:// 开头 → URI_LIST（单条或多行）
  ├─ base64 解码后命中上面两条 → 解包再判断
  └─ http(s):// 且未命中 → 当作订阅 URL 去拉取
        │
        ▼
SubscriptionFetcher.fetch(url)   // UA 轮换: "clash.meta" / "mihomo" / "ClashMetaForAndroid"；超时 15s；跟随重定向
  ├─ 响应头 subscription-userinfo → 流量/到期（upload=..; download=..; total=..; expire=..）
  ├─ profile-title / content-disposition → 订阅名称
  └─ 原文 → 加密存 Room（profiles.content_enc）
        │
        ▼
ClashYamlParser / UriParser  →  节点摘要（名称、类型、服务器:端口、是否含敏感字段）→ 存 profile 元数据（不存明文密码）
```

**URI 解析覆盖**：

| 协议 | scheme | 关键字段 |
|---|---|---|
| VLESS | `vless://uuid@host:port?type=tcp&security=reality&sni=..&fp=chrome&pbk=..&sid=..&flow=xtls-rprx-vision&encryption=..` | reality-opts、flow、encryption（后量子） |
| VMess | `vmess://base64(json)`（v2rayN 格式）、`vmess://uuid@host:port?...`（Xray URI 格式） | alterId、cipher、network、tls |
| Trojan | `trojan://password@host:port?sni=..&type=ws&path=..` | sni、ws/grpc、allowInsecure |
| Shadowsocks | `ss://base64(method:pass)@host:port#name`（SIP002）、旧式 `ss://base64(method:pass@host:port)` | 2022 系列 cipher、plugin |
| ShadowsocksR | `ssr://base64(...)` | protocol、obfs、params |
| Hysteria2 | `hysteria2://password@host:port?sni=..&obfs=salamander&obfs-password=..&insecure=1`、`hy2://` | obfs、端口跳跃 |
| Hysteria | `hysteria://host:port?auth=..&upmbps=..&downmbps=..` | — |
| TUIC | `tuic://uuid:password@host:port?congestion_control=bbr&alpn=h3` | v4 token / v5 uuid+password |
| AnyTLS | `anytls://password@host:port?sni=..&fp=chrome` | 新协议 |
| 其他 | `socks5://`、`http://`、`wireguard://`（尽力） | — |

解析规则对齐 mihomo 的 `common/convert` 行为（字段名、默认值），确保生成的 proxy Map 能被内核直接吃下。**解析器全部有单元测试**（每种协议 ≥ 2 个真实样例）。

**二维码**：CameraX `PreviewView` + ZXing `MultiFormatReader`（只识别 QR），扫到后把字符串交给 `SubscriptionParser.sniff`——所以扫订阅链接、扫单节点、扫整段 YAML 都能用同一个入口。相册选图解码（`RGBLuminanceSource`）一并支持。

### 5.6 存储与加密

**Room 表**（仅 4 张，保持简单）：

| 表 | 字段 | 说明 |
|---|---|---|
| `profiles` | id, name, type(YAML/URI/URL), source_url_enc, content_enc, userinfo_json, updated_at, sort | 订阅/配置；**原文与 URL 加密** |
| `traffic_daily` | date(主键), up_bytes, down_bytes | 每日流量累计 |
| `node_delay` | profile_id, group, node, delay, tested_at | 最近一次测速（可选，仅缓存） |
| `app_log` | 不落库 | 日志走内存环形缓冲 + 文件，不占数据库 |

**加密**：

```
Keystore 别名 kite_master（AES-256-GCM，setUserAuthenticationRequired(false)）
加密格式：Base64( 0x01 | 12字节随机IV | 密文 | 16字节tag )
```

- 只加密"订阅原文 / 订阅 URL / 节点凭据"。节点展示所需的名字、类型、延迟不加密（存内存或从内核 API 取）。
- 设置项（模式、DNS 选择、分应用名单、主题）存 DataStore 明文——不含敏感信息。
- `android:allowBackup="false"`，`dataExtractionRules` 排除全部数据，防止 ADB 备份把密文带走（换了设备 Keystore 密钥也没了，本来也解不开）。
- **备份恢复**（`BackupManager`）：导出 `kite-backup-YYYYMMDD.kitebak`（zip：`manifest.json` + `profiles/*.yaml` + `settings.json`），用**用户口令**派生密钥（PBKDF2-HMAC-SHA256，20 万次，随机盐）→ AES-256-GCM 整体加密。用 SAF（`ACTION_CREATE_DOCUMENT` / `ACTION_OPEN_DOCUMENT`）读写，不经过网络。恢复时校验版本号，合并或覆盖由用户选。

### 5.7 流量统计与延迟测试

- **实时速率**：`/traffic` WS 每秒 `{up, down}` → `TrafficRepository` 用 `StateFlow` 暴露给首页；每 60 秒把增量写入 `traffic_daily`（减少写库次数，进程被杀最多丢 1 分钟）。
- **通知栏速率**：节流到 2 秒刷新一次（每秒 notify 太耗电）。
- **延迟测试**：
  - 单节点：点节点右侧"测速"→ 调 `/proxies/{name}/delay`；超时 5s。
  - 全部测速：并发 8（`Semaphore(8)`），按结果排序；超时/失败显示 `--`。
  - 自动选最快：由内核 `url-test` 组完成（`interval: 300`，`tolerance: 50`）；首页"当前节点"读组当前选中项。另提供"测速并切到最快"：测完取最小延迟 → `PUT /proxies/{组}`。
  - 测速 URL 默认 `https://www.gstatic.com/generate_204`，设置里可换（国内建议 `https://cp.cloudflare.com/generate_204`）。

### 5.8 保活与华为 HarmonyOS 4.2 适配

**标准手段**：

1. **前台服务**：`startForeground(id, notification, FOREGROUND_SERVICE_TYPE_SPECIAL_USE)`（API 34+）；Manifest 声明 `foregroundServiceType="specialUse"` + `PROPERTY_SPECIAL_USE_FGS_SUBTYPE="vpn_proxy"`。`onStartCommand` 返回 `START_STICKY`。
2. **常驻通知**：`setOngoing(true)`、`setOnlyAlertOnce(true)`、低重要性渠道（`IMPORTANCE_LOW`，不响铃不弹窗），含"断开"动作按钮与当前节点/速率。
3. **快捷开关**：`TileService`（`android.service.qs_tile`），点击 toggle；锁屏状态用 `unlockAndRun`。
4. **引导页（`KeepAliveHelper`）**，首次连接成功后弹一次"华为保活设置"：
   - 忽略电池优化：`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`
   - 华为"应用启动管理"：`Intent` 跳 `com.huawei.systemmanager` 的启动管理页（类名按系统版本 try 多个候选：`com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity`、`com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity`），失败兜底跳应用详情页 `ACTION_APPLICATION_DETAILS_SETTINGS`
   - 提示"最近任务里下拉锁定 Kite 卡片"
   - 检测当前是否已忽略电池优化（`PowerManager.isIgnoringBatteryOptimizations`），未设置时首页显示一条可关闭的提示条
5. **开机自启（可选）**：`RECEIVE_BOOT_COMPLETED` + 记录"上次连接状态"，开机后仅恢复通知、不自动连接（避免误连），或按设置项自动连接。
6. **WorkManager 定时更新**：`PeriodicWorkRequest`（默认 6 小时，最小 15 分钟），`NetworkType.CONNECTED`；可选"仅 Wi-Fi"。

**华为特有坑（写进 `docs/HARMONYOS.md` 并实测）**：

- **logcat 不可见**：部分华为 ROM 上应用自身 `Log.*` 不输出到 logcat。→ 所有关键路径同时写 `files/logs/kite.log`（`FileLogger`），设置里提供"导出诊断日志"；调试时用 `adb shell run-as <包名> cat files/logs/kite.log`。
- **无 GMS**：不用 Firebase、不用 ML Kit GMS 版、不用 Google Play 服务；二维码用 ZXing core。
- **Material You 动态取色不可用**：`dynamicColor` 仅在 `Build.VERSION.SDK_INT >= 31` 且系统支持时启用，否则用固定品牌色（默认关闭动态色）。
- **通知权限**：Android 13+ 需运行时申请 `POST_NOTIFICATIONS`；华为通知管理里"允许通知"需用户手动开，引导页提示。
- **VPN 授权**：HarmonyOS 上首次连接仍走系统 `VpnService.prepare()` 对话框；若用户拒绝，`establish()` 返回 null，要给出明确提示而不是崩溃。
- **后台限制**：华为"应用启动管理"默认自动管理会杀后台，必须引导用户改为"手动管理"并打开三项开关；这是保活成功率的关键，比代码手段更重要。
- **targetSdk**：先按 35 编译；若 P70 Pro 上出现通知/前台服务行为异常，降 targetSdk 到 34 复测（compileSdk 不变）。

### 5.9 通知栏与快捷开关

- 通知内容：`Kite 已连接 · 香港 01 · 规则模式`；第二行 `↓ 1.2 MB/s  ↑ 128 KB/s`；动作：`断开`（`PendingIntent.getService` → `VpnController.disconnect`）。
- 点击通知 → 打开 `MainActivity`（`FLAG_ACTIVITY_SINGLE_TOP`）。
- 状态变化（连接/断开/切节点/切模式）立即 `notify`；速率刷新节流 2s。
- `TileService`：`onClick` → 若已连接则断开，否则 `VpnController.connect(lastProfile)`；`onStartListening` 时同步 `tile.state`（`STATE_ACTIVE` / `STATE_INACTIVE`）。

### 5.10 订阅定时更新与备份恢复

- **定时更新**：`SubscriptionUpdateWorker` 遍历"开启自动更新"的 profile → 拉取 → 解析 → 加密入库 → 若有变化且该 profile 正在使用 → 通知 `VpnController.reload()`（优先 `PUT /configs?force=true`，失败则重连）。失败重试（`Result.retry()`，退避）。结果写 `profiles.updated_at`，订阅页显示"上次更新：x 分钟前"。
- **手动更新**：订阅卡片下拉刷新 / 菜单"立即更新"。
- **备份**：见 §5.6。恢复后提示"需要重新连接生效"。

### 5.11 日志与隐私

- 内核日志：`/logs` WS → 内存环形缓冲（最近 500 条）→ 日志页实时展示，可按级别过滤、暂停滚动、复制、导出。
- App 日志：`FileLogger` 写 `files/logs/kite.log`（按天，保留 3 天）。
- **脱敏**：导出日志/配置时，正则把 `password|passwd|uuid|private-key|pre-shared-key|secret|token|pbk` 的值替换为 `***`。
- **零上传**：无统计 SDK、无崩溃上报、无广告；唯一网络请求是用户主动配置的订阅 URL、规则/Geo 更新（可选）与代理流量本身。README 与设置页明确写出。

---

## 6. 协议支持矩阵

| 协议 | mihomo 支持 | 我们的解析器 | 说明 |
|---|---|---|---|
| VLESS + Reality | ✅ | ✅ | `security=reality`、`pbk`/`sid`/`fp`/`sni` |
| VLESS + XTLS Vision | ✅ | ✅ | `flow=xtls-rprx-vision` |
| VLESS Encryption（后量子） | ✅（v1.19.13+） | ✅ | `encryption=mlkem768x25519plus...`，2025 年 Xray 新特性 |
| VMess | ✅ | ✅ | AEAD；v2rayN JSON 与 Xray URI 两种格式 |
| Trojan | ✅ | ✅ | TLS；可选 SS 层 |
| Shadowsocks（含 2022） | ✅ | ✅ | SIP002；2022-blake3-* |
| ShadowsocksR | ✅ | ✅ | 旧订阅兼容 |
| Hysteria2 | ✅ | ✅ | Salamander obfs、端口跳跃 |
| Hysteria v1 | ✅ | ✅ | 兼容旧订阅 |
| TUIC v5 | ✅ | ✅ | QUIC、BBR |
| **AnyTLS** | ✅ | ✅ | 2025 年新协议，机场逐步切换 |
| WireGuard | ✅ | 尽力 | `wireguard://` 字段较少见 |
| ShadowTLS v3 | ✅ | — | 走 YAML 配置 |
| Snell / SSH / SOCKS5 / HTTP | ✅ | SOCKS5/HTTP | YAML 配置 |

> 结论：**协议实现全部由 mihomo 承担**，我们只负责"把 URI 正确转成 mihomo 的 proxy Map"。所以"支持最新协议"= 跟进 mihomo 版本 + 解析器补字段，升级内核即可获得新协议。

---

## 7. 界面设计

### 7.1 信息架构（底部 4 个 Tab）

```
首页  |  节点  |  订阅  |  设置
```

- **首页**：连接按钮、当前节点、模式切换、实时速率、今日流量、保活提示条。
- **节点**：按代理组分组（`节点选择` / `自动选择` / 自定义组）；每行：名称、协议标签、延迟（带颜色：<100 绿 / <300 黄 / 其它红 / 超时灰）；支持搜索、测速全部、点击切换。
- **订阅**：订阅卡片（名称、节点数、到期/流量进度、上次更新）、添加（链接 / 粘贴 / 扫码 / 文件）、更新、删除、设为当前。
- **设置**：网络（IPv6、TUN 栈、DNS、fake-ip 开关、测速 URL）、分应用代理、自动更新订阅、保活与自启动、备份恢复、日志、关于（内核版本、开源许可）。

### 7.2 首页线框（一屏看清状态）

```
┌──────────────────────────────────┐
│  Kite                       ⚙    │
│                                  │
│           ╭──────────╮           │
│           │    ◉     │           │  ← 大圆钮：点击连接/断开
│           ╰──────────╯           │     已连接：主色光环；连接中：旋转
│           已连接 · 00:12:34       │
│                                  │
│  ┌────────────────────────────┐  │
│  │ 🇭🇰 香港 01    VLESS·Reality │  │  ← 当前节点卡片（点击 → 节点页）
│  │ 42 ms                  ⌄   │  │
│  └────────────────────────────┘  │
│                                  │
│     [ 规则 ]  [ 全局 ]  [ 直连 ]  │  ← 分段按钮，热切换
│                                  │
│   ↓ 1.2 MB/s      ↑ 128 KB/s     │
│   ▁▂▃▅▆▇▆▅▃▂▁▂▃▅▆▇▆▅            │  ← 60 秒滚动折线
│                                  │
│   今日 1.2 GB · 剩余 98.8 GB      │  ← 来自 subscription-userinfo
│                                  │
│   首页     节点     订阅     设置  │
└──────────────────────────────────┘
```

### 7.3 视觉规范

- **配色**：品牌主色 `#4F6BFF`（靛蓝）；连接态用主色，断开态用中性灰；错误 `#E5484D`，成功 `#30A46C`，警告 `#F5A524`。
- **深色**：背景 `#0F1115`、卡片 `#171A21`、描边 `#262B36`；浅色背景 `#F6F7FB`、卡片 `#FFFFFF`。跟随系统 / 强制浅色 / 强制深色三态。
- **圆角**：卡片 20dp、大按钮 36dp（圆形）、分段按钮 14dp。
- **字体**：系统默认；数字（速率、延迟、时间）启用 `tnum` 等宽数字，避免跳动。
- **动效**：连接按钮状态过渡 250ms + 呼吸光环；折线图 60 点滚动；列表项延迟变化 200ms 淡入。
- **深色启动**：`SplashScreen` API 按当前主题显示背景色，避免白闪。
- **中文**：默认 `values/strings.xml` 中文；所有文案走资源文件，不硬编码在 Composable 里。

### 7.4 关键交互

- 首次启动：空状态引导 → "添加订阅 / 扫码 / 导入配置"。
- 首次连接：系统 VPN 授权 → 成功后弹"华为保活设置"引导（仅华为设备，可跳过）。
- 点击节点：立即切换（`PUT /proxies/{组}`），首页节点卡片同步更新。
- 长按节点：复制名称 / 单独测速 / 查看详情（协议、服务器、端口——不显示密码）。
- 节点页右上角：测速全部、排序（默认 / 延迟升序）。

---

## 8. 构建与发布

### 8.1 本地构建（有电脑时）

```bash
# 1. 环境：JDK 17、Android SDK（platforms;android-35, build-tools;35.0.0）、NDK 27.2.x、Go 1.24
# 2. 编内核
cd native/core && gomobile bind -target=android/arm64 -androidapi 29 -o ../../app/libs/libclash.aar ./...
# 3. 编 APK
cd ../.. && ./gradlew :app:assembleDebug        # 调试包
./gradlew :app:assembleRelease                  # 发布包（需签名配置）
```

### 8.2 GitHub Actions（没有电脑也能出包）

两条 workflow：

**`build-core.yml`**（手动触发 / 内核版本变更时）：
1. `actions/checkout`（含子模块/Go 模块缓存）
2. `actions/setup-go`（1.24）
3. 安装 Android NDK（`android-actions/setup-android` + `sdkmanager "ndk;27.2.12479018"`）
4. `go install gomobile/gobind` + `gomobile init`
5. `gomobile bind ... -o app/libs/libclash.aar ./...`
6. 上传 artifact `libclash.aar`（供 `build-apk.yml` 下载，或直接在同一条 workflow 里编 APK）

**`build-apk.yml`**（push tag `v*` / 手动触发）：
1. checkout
2. setup JDK 17 + setup Go + NDK
3. 编译 `libclash.aar`
4. 还原 keystore：`echo "$KEYSTORE_BASE64" | base64 -d > keystore.jks`（Secrets：`KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`）
5. `./gradlew :app:assembleRelease`（`signingConfigs` 从环境变量读，不把密码写进仓库）
6. 重命名 `kite-<version>-arm64.apk`，上传 artifact + 创建 GitHub Release（`softprops/action-gh-release`）
7. 产物：APK 直接下载安装

**没有电脑的出包流程**：
1. 把代码推到自己的 GitHub 仓库（网页端也能建仓库、传文件，或让我生成后你上传）
2. 仓库 Settings → Secrets 里填 4 个签名变量（keystore 用 keytool 生成一次，可在网页端用 Actions 临时生成，或我提供生成脚本在 workflow 里首次自动生成并提示下载）
3. Actions → `Build APK` → Run workflow → 等 10–15 分钟 → 在 Release/Artifacts 下载 APK
4. 手机浏览器打开 Release 链接下载安装（华为需允许"安装未知应用"）

### 8.3 签名

- 自用：生成一个 `kite-release.jks`，保存好（丢了无法覆盖安装升级，只能卸载重装）。
- `signing.properties` 不进仓库（`.gitignore`），CI 用 Secrets 注入。
- Release 开启 R8 混淆 + 资源压缩；保留 gomobile 生成的类（`proguard-rules.pro` 里 `-keep class kitecore.** { *; }`，具体包名阶段 0 确定后补）。

---

## 9. 分阶段实施计划

| 阶段 | 内容 | 交付物 | 验收标准 |
|---|---|---|---|
| **0. 内核连通性验证** | Go 封装 + gomobile 编 AAR；最小 `KiteVpnService`（建 TUN → 写 fd 配置 → start → 浏览器能上网）；CI 能出包 | `kite-probe.apk` + 可复用的 `MihomoEngine`/`ConfigBuilder` 雏形 | 真机（P70 Pro）打开浏览器能访问外网；`/version` 返回 200；断开后 `ip addr show tun0` 为空；CI 构建成功 |
| **1. 工程骨架与 UI** | 主题/深色/导航/首页静态 UI/组件库；字符串资源 | 可运行的 UI 壳（假数据） | 首页与线框一致；深浅色切换正常；无崩溃 |
| **2. 解析与存储** | UriParser（9 种协议）、ClashYamlParser、SubscriptionParser、Fetcher、Keystore 加密、Room/DataStore | 解析器单测全绿；能导入订阅/URI/二维码并落库 | 每种协议样例解析正确；密文入库；重启后数据还在 |
| **3. VPN 服务与首页联通** | `VpnController` 状态机、通知、Tile、`ClashApiClient`、首页接真实状态 | 一键连接/断开、通知栏控制、首页显示当前节点/速率/时长 | 断连可重复 20 次不泄漏 fd；通知按钮可用；杀进程后通知消失且状态正确 |
| **4. 节点与规则** | 节点页、延迟测试、自动选择、模式切换、规则/直连 | 节点列表可测速、切换、排序；模式热切换 | 延迟数据与内核一致；切节点后首页同步；规则模式国内网站直连 |
| **5. 分应用/DNS/日志/流量** | 分应用选择页、DNS 设置、fake-ip 开关、日志页、流量统计页 | 分应用白/黑名单；日志实时滚动；今日流量准确 | 白名单下仅选中 App 走代理；日志可导出且脱敏 |
| **6. 订阅更新/备份/保活** | WorkManager 定时更新、备份恢复、华为保活引导、开机恢复 | 订阅自动更新；`.kitebak` 导入导出；保活引导页 | 手动改订阅内容后到点自动更新；备份换机可恢复；华为后台 2 小时不被杀（实测） |
| **7. 发布与打磨** | Release 混淆、图标/启动页、CI Release、文档、性能与耗电 | `v1.0.0` APK + `BUILD.md`/`HARMONYOS.md` | GitHub Release 可下载安装；冷启动 < 1.5s；待机 1 小时耗电 < 3% |

> 每阶段结束我会给出：完整代码文件 + 改了什么 + 怎么验证 + 已知问题。阶段 0 最关键——它决定内核路线是否成立，所以放在最前面，用最小成本验证。

---

## 10. 风险与备选方案

| 风险 | 可能性 | 影响 | 应对 |
|---|---|---|---|
| gomobile 编 mihomo 失败（CGO/linkname/Go 版本） | 中 | 高 | 阶段 0 第一件事就验证；失败切方案 B（c-shared + 手写 JNI），接口不变 |
| mihomo 主仓库 `tun.file-descriptor` 行为与预期不符 | 低 | 高 | 阶段 0 实测；不行则用 FlClash/CMFA 的 `sing_tun.New(LC.Tun{FileDescriptor: fd})` 方式在 Go 封装里直接调 listener（代码已确认可行） |
| 华为后台杀进程 | 高 | 中 | 前台服务 + 引导页 + 用户手动设置；文档写清"必须做哪三步"；这是系统行为，无法 100% 绕过 |
| 华为 logcat 不可见 | 中 | 低 | 文件日志 + 应用内日志页，已设计 |
| targetSdk 35 在 HarmonyOS 4.2 上的兼容问题 | 低 | 中 | 可降 targetSdk 34 复测；minSdk 29 不动 |
| 内置 Geo 数据使 APK 偏大 | 确定 | 低 | 只内置精简版（~10MB）；可改为首次下载 |
| 订阅 YAML 含未知字段导致内核解析失败 | 中 | 中 | 生成后先校验 + 回滚；日志给出内核报错原文；保留用户原文不修改 |
| GPL 合规 | 确定 | 低 | 项目整体 GPL-3.0，README 注明 mihomo 与参考项目出处 |

---

## 11. 许可证与合规

- mihomo 是 **GPL-3.0**。把 mihomo 链接进 APK 分发，整个 APK 属于衍生作品，必须 **GPL-3.0** 发布并提供源码。本项目按 GPL-3.0 发布，`LICENSE` 放仓库根目录。
- 参考项目（CMFA、FlClash、v2rayNG、NekoBox）均为 GPL-3.0：**只借鉴架构与思路，不复制代码**。若阶段 0 需要复用 CMFA `android-open` 分支的 TUN/protect 补丁，会在文件头写明来源与版权，并在 README 致谢。
- 不内置任何节点、订阅或机场信息；不提供"一键翻墙"内容，只做客户端工具。
- 隐私：零遥测、零上传；`allowBackup=false`；日志导出默认脱敏。

---

## 12. 待你确认的事项（回复"按默认"即按推荐项开工）

1. **项目名 / 包名**：默认 `Kite`，`applicationId = com.kite.proxy`（可改成你喜欢的）。
2. **内核集成路线**：默认 **gomobile AAR（同进程）**；若阶段 0 编译不过，自动切 c-shared + JNI 备选，不改变上层。
3. **国内直连规则数据**：默认 **APK 内置精简 GeoIP/GeoSite**（约 +10MB，离线可用，开箱即用）；备选是首次联网下载（APK 小 10MB，但首次可能慢）。
4. **底部 Tab**：默认 **首页 / 节点 / 订阅 / 设置** 四个，日志放"设置 → 日志"里；若你想日志独立成 Tab 也可以。
5. **备份方式**：默认 **本地文件导出/导入（口令加密）**，不做 WebDAV/云同步（零上传原则）。

确认后我从**阶段 0**开始：先给 Go 封装 + 最小 VpnService + 两条 GitHub Actions workflow 的完整代码，跑通"真机能上网"再往下。
