# 构建与验证指南（阶段 0）

> **阶段 0 已构建成功（2026-12-29）**：仓库 https://github.com/xmiao541-lgtm/kite （私有），
> 最新 Release `v0.1.5-probe`：https://github.com/xmiao541-lgtm/kite/releases/tag/v0.1.5-probe
> - `kite-v0.1.5-probe.apk`：78.6 MB（78,645,380 bytes），sha256 `66e102bded50813e4c602966bb173c632dda538a7f54360bd4dcc834c0b772da`
>   - **固定签名**：仓库 Secrets 已配置 `KEYSTORE_BASE64 / KEYSTORE_PASSWORD / KEY_ALIAS / KEY_PASSWORD`，所有 release 包用同一把密钥（CN=Kite，证书 SHA-256 `296dc5b7deff127abf07429473510636e70c90a917b9731ef527aae2b6d56f06`）签名，从 v0.1.5 起可直接覆盖安装。CI 里 `Decode keystore` 缺 Secret 会直接失败，`Verify signature` 会核对 `CN=Kite`
>   - 本地备份：`.workbuddy-ai/backup/keystore/`（keystore.b64 / password.txt / cert-sha256.txt），丢了就只能换新密钥、旧包无法再覆盖
>   - v0.1.4 及更早是 CI 临时 debug 密钥签名（每次构建都不同），所以升级到 v0.1.5 仍需最后一次卸载重装
> - `kite-debug.apk`：85.0 MB（debug 签名，仅排错用，不能与 release 包互覆盖）
> - 历史修复：v0.1.3 SnakeYAML 2.3→2.7（emoji 代理项越界崩溃）；v0.1.4 启动前预取 Geo 数据与规则集（jsDelivr 镜像 + geox-url）；v0.1.2 `hub.ApplyConfig` 启动控制面
> - APK 内原生库叫 `libgojni.so`（gomobile 的固定命名，59 MB），不是 `libclash.so`
> - 界面显示的“内核 1.10.0”是 mihomo 源码里 `constant.Version = "1.10.0"` 的固定值（实际代码是 v1.19.32），不是解析错误

本文覆盖三件事：**没电脑怎么出包**、**有电脑怎么本地构建**、**拿到 APK 后怎么在 P70 Pro 上验证**。

---

## 1. 现在的仓库里有什么

```
kite/
├─ native/core/                 Go 封装：kitecore.go / log.go / go.mod
├─ app/                         Android 工程（Compose + VpnService + ConfigBuilder）
├─ .github/workflows/
│  ├─ build-core.yml            只编内核 → libclash.aar（调试内核编译问题用）
│  └─ build-apk.yml             编内核 + 编 APK + 上传 / 发 Release
├─ examples/probe-config.yaml   阶段 0 最小测试配置（换成你的节点）
└─ docs/                        设计稿与本文
```

阶段 0 只需要一个真实节点（任意协议，Clash YAML 格式）就能验证整条链路。

---

## 2. 没电脑：用 GitHub Actions 出包

### 2.1 把代码放到 GitHub

- **有电脑**：`git init && git add . && git commit -m "stage 0" && git branch -M main && git remote add origin https://github.com/<你的用户名>/kite.git && git push -u origin main`
- **只有手机/网页**：在 GitHub 网页新建仓库 `kite` → Add file → Upload files，把整个项目拖进去。
  ⚠️ 网页拖拽可能漏掉 `.github` 这种点开头的目录；如果 Actions 页面没有 workflow，就手动建文件：
  Add file → Create new file → 文件名填 `.github/workflows/build-apk.yml` → 粘贴内容 → Commit。

### 2.2 跑构建

1. 打开仓库 → **Actions** 标签页
2. 左侧选 **Build APK** → 右侧 **Run workflow** → 绿色按钮
3. 等 10–15 分钟（第一次要下载 Go 依赖、NDK、Gradle 依赖）
   - 如果 Run workflow 后一直停在 **Queued** 超过几分钟：改用打 tag 触发（Releases → Draft a new release → tag 填 `v0.1.2` → Publish），tag 触发的运行会立刻开始，并自动把 APK 挂到 Release 上
4. 构建完成后，在本次运行页面底部 **Artifacts** 下载 `kite-apk.zip`，解压得到：
   - `kite-manual.apk`：release 包，直接装（没配签名时用 debug 签名，可以安装）
   - `kite-debug.apk`：debug 包，支持 `adb shell run-as` 看内部文件，**排错时用这个**

> 想让每个版本自动出现在 Release 页：在仓库里打 tag（网页端 Releases → Draft a new release → 填 `v0.1.0` → Publish），会触发 `Build APK` 并把 APK 挂到 Release 上，手机浏览器直接点链接下载。

### 2.3 可选：固定签名（以后升级不用卸载重装）

不配也能用（debug 签名）。想固定签名时：

1. 在电脑上生成一次 keystore（只需一次，**文件丢了以后只能卸载重装**）：
   ```bash
   keytool -genkeypair -v -keystore kite-release.jks -alias kite -keyalg RSA -keysize 2048 -validity 10000
   ```
2. 转成 base64：`base64 -w0 kite-release.jks`（Windows PowerShell：`[Convert]::ToBase64String([IO.File]::ReadAllBytes("kite-release.jks"))`）
3. 仓库 **Settings → Secrets and variables → Actions → New repository secret**，添加 4 个：
   - `KEYSTORE_BASE64`：上一步的 base64 字符串
   - `KEYSTORE_PASSWORD`：keystore 密码
   - `KEY_ALIAS`：`kite`
   - `KEY_PASSWORD`：key 密码
4. 重新 Run workflow，workflow 会自动用你的签名。

### 2.4 只调试内核编译（可选）

Actions → **Build Core (libclash.aar)** → Run workflow。成功后在 Artifacts 下载 `libclash-aar`，本地放到 `app/libs/libclash.aar` 即可跳过编内核。

---

## 3. 有电脑：本地构建

前置：JDK 17、Android SDK（`platforms;android-35`、`build-tools;35.0.0`）、NDK `27.2.12479018`、Go 1.24+。

```bash
# 1. 编译内核
go install golang.org/x/mobile/cmd/gomobile@latest
go install golang.org/x/mobile/cmd/gobind@latest
export PATH="$PATH:$(go env GOPATH)/bin"
gomobile init

cd native/core
# 新版 gomobile 要求 x/mobile 出现在当前模块依赖图里（用 tool 指令固定，go mod tidy 不会删掉）
go get -tool golang.org/x/mobile/cmd/gobind@latest
go mod tidy
mkdir -p ../../app/libs
gomobile bind -v -target=android/arm64 -androidapi 29 \
  -ldflags="-s -w -extldflags=-Wl,-z,max-page-size=16384" \
  -o ../../app/libs/libclash.aar .

# 2. 编译 APK（用 Android Studio 打开项目，或命令行）
cd ../..
gradle :app:assembleDebug      # 输出 app/build/outputs/apk/debug/app-debug.apk
```

> 没有 `gradlew` 脚本文件（没提交 wrapper 的 jar），命令行直接用系统安装的 Gradle 8.9+，或用 Android Studio 打开会自动配置。

---

## 4. 真机验证清单（P70 Pro / HarmonyOS 4.2）

### 4.1 基本流程

1. 安装 APK（华为会提示"允许安装未知应用"，允许即可）
2. 打开 Kite，允许通知权限
3. 把 `examples/probe-config.yaml` 整段粘贴进输入框，**把节点换成你自己的真实节点**（服务器、端口、密码、加密方式）
4. 点 **保存并连接**
5. 系统弹出"VPN 连接请求"→ 确定
6. 状态变成 `已连接 · 内核 v1.19.x · 控制端口 xxxxx`
7. 浏览器访问 `https://ip.sb`，IP 应变成你的节点 IP
8. 回到 Kite 点 **断开**，浏览器应恢复直连

### 4.2 用 adb 确认（装 debug 包）

```bash
# TUN 是否存在（应看到 tun0，mtu 9000）
adb shell ip addr show tun0

# 生成的运行时配置里 fd 是否注入（file-descriptor: 数字）
adb shell run-as com.kite.proxy cat files/mihomo/config.yaml | grep -E "file-descriptor|external-controller|enhanced-mode"

# App 日志（华为 ROM 上 logcat 看不到应用日志，以文件为准）
adb shell run-as com.kite.proxy cat files/logs/kite.log

# 内核日志
adb shell run-as com.kite.proxy cat files/mihomo/logs/core.log

# 断开后：TUN 应消失，进程里不应再有 tun 的 fd
adb shell ip addr show tun0
adb shell "ls -l /proc/$(pidof com.kite.proxy)/fd | grep -c tun"   # 期望 0
```

### 4.3 阶段 0 验收标准

- [ ] Actions 构建成功，产出 APK
- [ ] 真机安装、授权、连接成功，状态显示内核版本
- [ ] 浏览器能通过节点上网（IP 变化）
- [ ] 断开后恢复直连，`tun0` 消失
- [ ] 连续连接/断开 5 次不崩溃、不泄漏 fd

---

## 5. 常见问题

| 现象 | 原因与处理 |
|---|---|
| `Build Core` 失败：`gomobile: go version not supported` | `golang.org/x/mobile@latest` 还没跟上你的 Go 版本。把 workflow 的 `go-version` 降到 `1.23`，或把 `@latest` 换成 `@master` |
| `go mod tidy` 报 mihomo 版本不存在 | 改 `native/core/go.mod` 里的版本号（去 github.com/MetaCubeX/mihomo/releases 找最新 tag） |
| `go: updates to go.mod needed` / 找不到 go.sum | 正常，CI 里 `go mod tidy` 会自动生成；本地也一样先 `go mod tidy` |
| Gradle 报 `Could not find libs/libclash.aar` | 还没编内核。先跑 `Build Core` 或本地 `gomobile bind`，把 AAR 放到 `app/libs/` |
| Kotlin 编译报 `Unresolved reference: kitecore` | gomobile 生成的类名不是 `kitecore.Kitecore`。解压 AAR 看：`unzip -p app/libs/libclash.aar classes.jar > /tmp/c.jar && jar tf /tmp/c.jar \| grep -i kite`，按实际类名改 `MihomoEngine.kt`（只改这一个文件） |
| 连接后提示"内核启动超时" | 看 `files/mihomo/logs/core.log`。最常见：配置里有 `GEOSITE`/`GEOIP` 规则，内核在下载 Geo 数据（第一次慢）→ 先用 `examples/probe-config.yaml` 这种不含 Geo 规则的配置验证；或配置里 `proxies` 格式不对 |
| 连接成功但上不了网 | ① 节点本身不可用（先在别的客户端确认）；② 配置的规则把流量走了 DIRECT；③ 看 `core.log` 里有没有 `match ... using ...` 的转发记录 |
| `gomobile bind requires golang.org/x/mobile in the current module` | 新版 gomobile 要求模块里声明 x/mobile。已在 workflow 里加了 `go get -tool golang.org/x/mobile/cmd/gobind@latest`，本地构建也要先跑这一句 |
| `log.Level is not a type` / `undefined: log.SetLogger` | mihomo v1.19.x 的日志 API 是 `log.Subscribe()` 事件流 + `log.SetLevel(log.INFO)`，`log.go` 已按此实现；升级 mihomo 后若报错，先看 `log/log.go` 源码 |
| Actions 一直 Queued 不动 | 见 §2.2：改用打 tag 触发 |
| APK 77 MB 偏大 | 主要是 `libgojni.so`（mihomo + gVisor 栈，58 MB）。后续可用 build tags 裁剪协议/栈，阶段 7 再优化 |
| 华为上 `adb logcat` 看不到应用日志 | 已知现象，用 `files/logs/kite.log` 和 `files/mihomo/logs/core.log` |
| `run-as` 提示 package not debuggable | 你装的是 release 包，换 `kite-debug.apk` |
| 安装时提示签名冲突 | 之前装过同包名的 debug 包，先卸载再装 |

---

## 6. 阶段 0 的已知限制（后续阶段补）

- 只支持 **Clash YAML** 或返回 YAML 的订阅链接；`vless://` 等单节点链接、二维码 → 阶段 2
- 订阅不落库、不加密（存 `files/probe-source.yaml` 明文）→ 阶段 2 换成 Room + Keystore
- 没有节点列表/测速/模式切换/分应用/流量统计/日志页 → 阶段 3–5
- 没有订阅定时更新、备份、保活引导 → 阶段 6
- release 未开混淆 → 阶段 7
- 明文流量全局放开（`usesCleartextTraffic=true`）→ 阶段 5 收紧

> 阶段 0 的唯一目标是证明"真机能上网"。只要这一条通过，后面都是常规功能开发。
