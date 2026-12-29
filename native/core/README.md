# native/core —— mihomo 内核封装

这个目录只有两个 Go 文件：`kitecore.go`（Start / Stop / Version）和 `log.go`（内核日志落文件）。
用 `gomobile bind` 编成 `app/libs/libclash.aar`，Kotlin 侧通过 `kitecore.Kitecore` 调用。

## 编译

```bash
# 环境：Go 1.24+、Android NDK r27、ANDROID_NDK_HOME 指向 NDK 目录
go install golang.org/x/mobile/cmd/gomobile@latest
go install golang.org/x/mobile/cmd/gobind@latest
export PATH="$PATH:$(go env GOPATH)/bin"
gomobile init

cd native/core
go mod tidy
mkdir -p ../../app/libs
gomobile bind -v -target=android/arm64 -androidapi 29 \
  -ldflags="-s -w -extldflags=-Wl,-z,max-page-size=16384" \
  -o ../../app/libs/libclash.aar .
```

## 生成的 Java 类

gomobile 会把包名 `kitecore` 作为 Java 包名、首字母大写作为类名，生成：

```java
package kitecore;
public final class Kitecore {
    public static void start(String homeDir, String configPath) throws Exception;
    public static void stop();
    public static String version();
}
```

Kotlin 里就是 `kitecore.Kitecore.start(homeDir, configPath)`。如果不确定，解压 AAR 确认：

```bash
unzip -p app/libs/libclash.aar classes.jar > /tmp/classes.jar
jar tf /tmp/classes.jar | grep -i kite
```

## 排查

- `log.SetLogger` 编译失败：mihomo 的日志接口变了，先删掉 `kitecore.go` 里 `log.SetLogger(l)` 这一行（功能不受影响，日志会走 stdout）。
- `gomobile: go version not supported`：把 `golang.org/x/mobile` 换成 `@master` 再装一次。
- 解析配置失败 / TUN 启动失败：看 `files/mihomo/logs/core.log`（真机上用 `adb shell run-as com.kite.proxy cat files/mihomo/logs/core.log`）。
