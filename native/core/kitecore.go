// Package kitecore 是 Kite 对 mihomo 内核的极薄封装。
//
// 只做三件事：设置工作目录、加载配置并启动内核、停止内核。
// TUN 的 fd 不经过这里，而是由 Kotlin 侧写进 config.yaml 的 tun.file-descriptor。
package kitecore

import (
	"fmt"
	"os"
	"path/filepath"
	"sync"
	"sync/atomic"
	"syscall"

	"github.com/metacubex/mihomo/component/dialer"
	"github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/hub"
	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/hub/route"
	"github.com/metacubex/mihomo/log"
)

// SocketProtector 由 Kotlin 侧实现，直接委托给 VpnService.protect(fd)。
// gomobile bind 会把它导出为 Java/Kotlin 接口 kitecore.SocketProtector。
type SocketProtector interface {
	Protect(fd int32) bool
}

var (
	mu      sync.Mutex
	running bool
	logger  *fileLogger

	protectOK   atomic.Int64
	protectFail atomic.Int64
)

// installSocketHook 把 Android VpnService.protect 注入 mihomo 的拨号器。
//
// 这是 FlClash / ClashMetaForAndroid 与官方 mihomo 共同采用的 Android 数据面做法：
// 本 App 不调用 addDisallowedApplication，所有流量都进 TUN；内核建立到代理节点 /
// 上游 DNS 的 socket 时通过 VpnService.protect 标记，使其绕过 TUN 走物理网卡，
// 避免出站回环。mihomo 官方的 dialer.DefaultSocketHook 注释明确写着供 CMFA 使用。
func installSocketHook(protector SocketProtector) {
	if protector == nil {
		dialer.DefaultSocketHook = nil
		return
	}
	protectOK.Store(0)
	protectFail.Store(0)
	dialer.DefaultSocketHook = func(network, address string, conn syscall.RawConn) error {
		var ok bool
		if err := conn.Control(func(fd uintptr) {
			ok = protector.Protect(int32(fd))
		}); err != nil {
			protectFail.Add(1)
			log.Warnln("[Kite] protect control failed %s %s: %v", network, address, err)
			return err
		}
		if !ok {
			protectFail.Add(1)
			log.Warnln("[Kite] protect rejected %s %s", network, address)
			return nil
		}
		protectOK.Add(1)
		return nil
	}
}

// Start 加载 configPath 指向的 YAML 并启动 mihomo（含 TUN listener、DNS、规则）。
// homeDir 是内核工作目录：geo 数据、cache.db、日志都会放在这里。
// protector 为 Android VpnService.protect 回调；非 Android 上传 nil 即可。
// 返回 nil 表示 ApplyConfig 已成功执行；控制面是否就绪由调用方轮询 /version 判断。
func Start(homeDir, configPath string, protector SocketProtector) error {
	mu.Lock()
	defer mu.Unlock()
	if running {
		return nil
	}

	absHome, err := filepath.Abs(homeDir)
	if err != nil {
		return err
	}
	if err := os.MkdirAll(absHome, 0o700); err != nil {
		return err
	}
	constant.SetHomeDir(absHome)

	// mihomo v1.19.x 的日志 API：log.Subscribe() 拿事件流，log.SetLevel(log.INFO) 设级别
	if logger == nil {
		if l, err := startFileLogger(absHome); err == nil {
			logger = l
		}
	}
	log.SetLevel(log.INFO)
	installSocketHook(protector)

	cfg, err := executor.ParseWithPath(configPath)
	if err != nil {
		return fmt.Errorf("解析配置失败: %w", err)
	}
	// 必须走 hub.ApplyConfig：它会先 applyRoute 启动 ExternalController（REST API），
	// 再调 executor.ApplyConfig 启动 TUN / DNS / 规则。
	// 直接调 executor.ApplyConfig 不会启动控制面（mihomo v1.19 的行为）。
	hub.ApplyConfig(cfg)
	running = true
	return nil
}

// Stop 停止内核：关闭所有 listener（含 TUN）、断开全部连接。
func Stop() {
	mu.Lock()
	defer mu.Unlock()
	if !running {
		return
	}
	// 关闭控制面 HTTP 服务：空地址会让 route.start 关掉已有 server
	route.ReCreateServer(&route.Config{})
	executor.Shutdown()
	installSocketHook(nil)
	running = false
	if logger != nil {
		logger.Close()
		logger = nil
	}
}

// Version 返回 mihomo 版本号，用于就绪探测与"关于"页。
func Version() string {
	return constant.Version
}

// ProtectStats 返回 protect 成功 / 失败次数，用于诊断 TUN 数据面。
func ProtectStats() string {
	return fmt.Sprintf("protect ok=%d fail=%d", protectOK.Load(), protectFail.Load())
}
