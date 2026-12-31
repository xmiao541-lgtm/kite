# Kite · 华为 HarmonyOS 4.2 适配与保活记录

> 目标设备：华为 P70 Pro（HarmonyOS 4.2，底层 Android 12 / API 31），minSdk 29 / targetSdk 35。
> 本文记录代码中的适配措施与 Android 13 模拟器实测校准结果；真机后台时长需在 P70 Pro 上最终确认。

## 1. 服务端保活（代码已实现）

| 措施 | 位置 | 说明 |
|---|---|---|
| 前台服务 | `KiteVpnService` / `AndroidManifest.xml` | `startForeground(..., FOREGROUND_SERVICE_TYPE_SPECIAL_USE)`，Manifest 声明 `foregroundServiceType="specialUse"` + `PROPERTY_SPECIAL_USE_FGS_SUBTYPE=vpn_proxy` |
| 常驻低重要性通知 | 通知渠道 `IMPORTANCE_LOW` | `setOngoing(true)`、`setOnlyAlertOnce(true)`，带「断开」动作按钮 |
| `START_STICKY` | `KiteVpnService.onStartCommand` | 进程被系统回收后尝试重建 |
| 快捷开关 | `KiteTileService` | 下拉通知栏一键连接/断开 |
| 电池优化引导 | `KeepAliveHelper` / `HuaweiCompat` | 检测 `PowerManager.isIgnoringBatteryOptimizations`，未忽略时首页提示条 + 设置页一键跳转 |
| 华为启动管理跳转 | `HuaweiCompat.openStartupManager` | 依次尝试多个 `com.huawei.systemmanager` 候选 Activity，失败兜底应用详情页 |
| 定时订阅更新 | `SubscriptionUpdateWorker` | WorkManager 每 6 小时，仅在内容变化时重载连接 |
| 开机恢复 | `BootReceiver` | 默认关闭，用户显式开启「开机自动连接」且上次为连接态时恢复 |

**用户必须手动完成的三步（系统行为，代码无法绕过）**：

1. 设置 → 应用 → Kite → 电池 → 忽略电池优化；
2. 设置 → 应用 → 应用启动管理 → Kite 改为「手动管理」，打开「自启动」「关联启动」「后台活动」；
3. 最近任务里下拉锁定 Kite 卡片。

## 2. 华为 ROM 特有坑

- **logcat 不可见**：部分华为 ROM 上应用自身 `Log.*` 不输出到 logcat。所有关键路径同时写 `files/logs/kite.log`（`FileLogger`，按天保留 3 天）；设置页 →「诊断日志」可复制脱敏精简版并导出完整版；调试可用 `adb shell run-as com.kite.proxy cat files/logs/kite.log`。
- **无 GMS**：不依赖 Firebase、ML Kit GMS 版与 Google Play 服务；二维码使用 ZXing core 3.5.4 + CameraX（纯 Java/Kotlin），相册选图也可解码。
- **Material You 动态取色不可用**：`KiteTheme` 固定品牌色 `#4F6BFF`（深色 `#6C82FF`），提供跟随系统 / 浅色 / 深色三态；Android 启动页使用 `Theme.SplashScreen` 品牌色背景避免白闪。
- **通知权限**：Android 13+ 首次启动申请 `POST_NOTIFICATIONS`；华为通知管理需用户确认「允许通知」，否则常驻通知不显示。
- **VPN 授权**：首次连接走 `VpnService.prepare()` 系统对话框；拒绝时 `establish()` 返回 null，App 给出明确提示而非崩溃。
- **明文流量**：本地控制面是 `http://127.0.0.1:<随机端口>`，部分机场订阅仍是 `http://`，因此当前 `usesCleartextTraffic="true"`；控制面端口随机、secret 随机 32 字节且只绑定回环。

## 3. 内核与 TUN 参数（模拟器实测校准）

Android 13 x86_64 模拟器端到端验证（含浏览器真实 HTTP 200 连接）后定稿：

- TUN 地址 `198.18.0.1/30`，虚拟 DNS `198.18.0.2`，MTU 9000；
  mihomo v1.19.32 强制从 `dns.fake-ip-range: 198.18.0.1/16` 派生 TUN 地址，会忽略 `tun.inet4-address`，因此 Android 侧必须对齐 `198.18.0.1/30`。
- 内核编译标签 `-tags "cmfa with_gvisor"`：
  - `cmfa` 使 `listener/sing_tun` 选空 `buildAndroidRules`，避免普通 App 读 `/data/system/packages.xml` 报 `permission denied`；
  - `with_gvisor` 为 `tun.stack: mixed` 必需。
- 回环避免：`dialer.DefaultSocketHook` → `VpnService.protect(fd)`；**不**调用 `addDisallowedApplication(本包名)`。
- Geo 数据预取必须在 `builder.establish()` 之前完成，否则 TUN 建立而内核未启动期间本 App 自身 DNS 超时。
- 规则：`GEOIP,private,DIRECT,no-resolve` / `GEOSITE,private,DIRECT` / `GEOSITE,cn,DIRECT` / `MATCH,PROXY`。**不使用** `GEOIP,cn,DIRECT`：国内 DoH 可能把 `www.gstatic.com` 解析到国内 CDN IP，导致 Google 域名误判直连。

## 4. 待真机确认项

- 华为后台 2 小时保活成功率（受 EMUI/HarmonyOS 省电策略与用户设置影响）。
- 若 targetSdk 35 在 P70 Pro 上出现通知或前台服务行为异常，可将 `targetSdk` 降至 34 复测，`compileSdk` 与 `minSdk` 不变。
