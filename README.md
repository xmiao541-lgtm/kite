# Kite

基于 [mihomo](https://github.com/MetaCubeX/mihomo) 与 [sing-box](https://github.com/SagerNet/sing-box) 双内核的 Android 代理客户端：Kotlin + Jetpack Compose + Material 3，`VpnService` + TUN 全局代理，无需 root。优先适配 arm64 与华为 HarmonyOS 4.2（P70 Pro 实测）。

设计稿见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)，构建说明见 [docs/BUILD.md](docs/BUILD.md)，APK 见 [Releases](https://github.com/xmiao541-lgtm/kite/releases)。

## v1.0.1 完整版

- **内核**：`native/core` Go 薄封装 → `gomobile bind` 编成 `libclash.aar` 打进 APK；Kotlin 建立 TUN 并把 fd 注入 `tun.file-descriptor`，同进程 JNI 启动。
- **配置**：订阅只作为节点清单，Kite 自控生成 DNS（fake-ip + 国内加密 DNS）、TUN（mixed / MTU 9000 / dns-hijack）、国内直连规则与 `AUTO` / `PROXY` 分组；自动剔除机场公告伪节点。
- **订阅**：Clash YAML / base64 URI 列表 / 单节点 URI 嗅探解析；订阅原文与地址用 Android Keystore AES-256-GCM 加密落盘；手动导入、更新、启用/删除、定时更新。
- **界面**：首页（大圆连接按钮、当前节点、模式分段、实时速率折线、流量）、节点（搜索、延迟色标、排序、批量测速、点击切换）、订阅、设置（网络/TUN 栈、分应用、主题、保活、脱敏日志导出、关于）。
- **控制面**：`ClashApiClient` 覆盖 `/version`、`/proxies`、`/proxies/{name}/delay`、`PUT /proxies/{group}`、`/configs`、`PATCH /configs`、`/connections`、`/traffic`、`DELETE /connections`。
- **后台**：常驻前台通知、快捷开关 `TileService`、华为启动管理/电池优化引导、`WorkManager` 定时订阅更新。
- **隐私**：零遥测、零上传；`allowBackup=false`；日志/配置导出统一脱敏（`password/uuid/secret/... → ***`）。

## v1.0.3 / v1.0.4 / v1.0.5 模拟器实测修复

在 Android 13 x86_64 模拟器上用本地 HTTP CONNECT 出口做端到端数据面验证，逐项定位并修复：

- `dialer.DefaultSocketHook` → `VpnService.protect(fd)`，不再 `addDisallowedApplication(本包名)`，内核出站不再回环。
- `gomobile bind -tags "cmfa with_gvisor"`：绕开 `/data/system/packages.xml` 权限拒绝，启用 `mixed` 栈。
- TUN 地址对齐 mihomo v1.19.32 的 fake-ip 派生值 `198.18.0.1/30`、DNS `198.18.0.2`。
- Geo 预取移到 `VpnService.Builder.establish()` 之前；移除 `GEOIP,cn,DIRECT`，避免国内 DoH 把 Google 域名解析到国内 CDN 后直连。
- v1.0.4：修复 Android Keystore AES-GCM 导入订阅时的 `Caller-provided IV not permitted`（加密不传 IV、解密显式传 `GCMParameterSpec(128, iv)`），导入与「立即更新」均在模拟器复测通过。
- v1.0.5：修复诊断导出在主线程访问控制面导致「控制面不可达 / 当前节点为空」的问题（导出移到 IO 线程），并避免切 Tab 取消协程时误报「更新订阅失败」。
- v1.0.6（架构 §9 阶段 5）：DNS 设置（加密 DoH / 本地 UDP / 自定义 DNS + fake-ip 开关）、每日流量累计（首页显示今日上下行）、实时日志页（内核/运行日志切换、级别过滤、搜索、暂停滚动、脱敏复制与导出）、`ConfigBuilder` 单元测试（3 项全绿）与 CI 单测步骤。
- v1.0.7（架构 §9 阶段 6 / 7）：按 FlClash Dashboard 风格重构界面（状态大卡 + 圆形开关与柔和光晕、28dp 连续圆角与四级 surface 分层、状态胶囊、延迟色标、双序列速率图、浮动底部导航、品牌色 SplashScreen）；订阅 `subscription-userinfo` 流量/到期展示、每个订阅独立自动更新开关、ZXing + CameraX 扫码与相册识别导入、口令加密 `.kitebak` 备份恢复（PBKDF2 20 万次 + AES-256-GCM）、开机自动连接开关（默认关闭）、Release R8 混淆与 `docs/HARMONYOS.md`。
- v1.0.8：修复「代理可用但界面仍显示未连接」——以 mihomo 控制面 `/version` 为权威校正 UI 状态（进程重建 / 服务复用导致内存状态丢失时自动恢复），服务复用时主动同步状态与通知；断开时删除控制面索引并显式 `ParcelFileDescriptor.adoptFd(fd).close()`，避免幽灵 TUN。新增 `VpnStateResolverTest` 单测。
- v1.0.9：定位并修复 v1.0.6 引入的真正根因——mihomo `GET /traffic` 是永不结束的 chunked 持续流，原 `ClashApiClient.traffic()` 用 `body.string()` 等待流结束，导致 `KiteStore.poll()` 永久阻塞在流量采样、UI 状态再也不刷新（而内核与代理完全正常）。改为只读第一帧 JSON 后立即关闭响应，并新增 `ClashApiClientTrafficTest` 流式回归单测。Android 13 模拟器端到端实测：连接后界面显示「运行中 / 隧道已建立 / AUTO / 130ms」，Chrome 访问 gstatic 经代理出口且速率与今日流量实时更新，切后台再返回状态保持。
- v1.0.10：补齐架构 §5.6 通知栏实时速率（2 秒节流刷新 `↓ / ↑`，断开即停）与 §5.8 首次连接成功后的华为保活引导弹窗（`keepAliveShown` 只弹一次）；模拟器实测 20 次反复连接/断开无 fd 泄漏。

## v1.0.14：双内核 + 体验/电量/体积优化

- **双内核**：`mihomo 1.10.0` + `sing-box 1.14.13` 合并为单个 gomobile AAR（一套 `go.Seq` / `libgojni.so`）；设置页可选「自动 / mihomo / sing-box」。自动模式按节点协议分流：含 `openvpn/openconnect/tailscale` 等 sing-box 独有协议时选 sing-box；含 `ssr/mieru/juicity/h3` 等 mihomo 协议时选 mihomo；其余默认 mihomo。
- **配置与控制面**：`SingBoxConfigBuilder` 将 Clash YAML 平移为 sing-box JSON（1.14 DNS fakeip 段、clash_api、路由规则、策略组）；双内核共用 `files/mihomo/api.json` 与 `groups.json`（含 `kernel` 字段），UI 与控制面代码统一复用。
- **界面**：首页实时连接迷你列表、订阅信息卡（已用/总量 + 到期日）、节点协议徽章 + 国旗语义 + 延迟三级色标（`<200` 绿 / `<500` 黄 / `≥500` 红）、订阅文件导入。
- **电量**：前台 1.5s 全量轮询，后台连接中 20s 仅查 `/traffic`，后台未连接 30s；通知栏速率刷新 2s → 10s；修复前台生命周期桥注册过晚导致始终 30s 轮询的问题。
- **体积**：release 仅 arm64；R8 保留 `kitecore/libbox/go` JNI 绑定类；移除未使用组件与旧内核 AAR，单测与模拟器双内核全流程实测通过。

## v1.0.15：订阅链接可编辑 / 复制 / 粘贴 / 导出

- **编辑**：订阅卡片新增「编辑链接」，弹窗可改订阅名称与订阅链接（支持「从剪贴板粘贴」），保存后重新拉取校验并即时更新加密存储与卡片，当前订阅同步刷新 `probe-source.yaml`。
- **复制**：订阅卡片新增「复制链接」，一键复制该订阅的明文链接（存储层仍为 Keystore AES-256-GCM 加密）。
- **粘贴**：添加订阅输入框新增「粘贴」按钮，读取剪贴板文本填入；剪贴板为空或非文本时给出提示。
- **导出**：订阅列表标题栏「导出链接」可把全部订阅链接汇总为 `# Kite 订阅链接导出` 文本，一键复制到剪贴板或导出为 `.txt`（系统文档选择器保存）。

## 构建

无需本地环境：推送 tag `v*` 触发 GitHub Actions，自动编译内核 + 签名 APK 并发布 Release（签名密钥通过仓库 Secrets 注入）。本地构建见 `docs/BUILD.md`。

## 许可证与致谢

GPL-3.0（因为链接了 GPL-3.0 的 mihomo）。详见 [LICENSE](LICENSE)。
架构与交互参考 [ClashMetaForAndroid](https://github.com/MetaCubeX/ClashMetaForAndroid)、[FlClash](https://github.com/concord-net/FlClash)、[v2rayNG](https://github.com/2dust/v2rayNG)、[NekoBox](https://github.com/MatsuriDayo/NekoBoxForAndroid)，仅借鉴思路，不复制源码。
