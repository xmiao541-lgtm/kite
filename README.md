# Kite

基于 [mihomo](https://github.com/MetaCubeX/mihomo) 的 Android 代理客户端：Kotlin + Jetpack Compose + Material 3，`VpnService` + TUN 全局代理，无需 root。优先适配 arm64 与华为 HarmonyOS 4.2（P70 Pro 实测）。

> 当前进度：**阶段 0（内核连通性验证）已构建成功**，APK 见 [Releases](https://github.com/xmiao541-lgtm/kite/releases)（`v0.1.1-probe`）。设计稿见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)，构建说明见 [docs/BUILD.md](docs/BUILD.md)。
> 仓库目前是私有的，可在 Settings → General → Danger Zone 改成 Public。

## 阶段 0 做了什么

- `native/core`：约 100 行 Go 封装（Start / Stop / Version），`gomobile bind` 编成 `libclash.aar`
- `KiteVpnService`：建 TUN → fd 注入 `tun.file-descriptor` → 启动 mihomo → 轮询 `/version`
- `ConfigBuilder`：把粘贴的 Clash YAML 合并成运行时配置（覆写 tun / dns fake-ip / 控制面）
- 最小 Compose 界面：粘贴配置、连接/断开、看状态与日志
- 两条 GitHub Actions：编内核、编 APK（没电脑也能出包）

## 许可证

GPL-3.0（因为链接了 GPL-3.0 的 mihomo）。详见 [LICENSE](LICENSE)。
