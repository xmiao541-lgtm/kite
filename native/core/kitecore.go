// Package kitecore is a thin wrapper around the mihomo core.
//
// TUN file-descriptor is injected by Kotlin through config.yaml (tun.file-descriptor);
// the Android VpnService.protect hook is installed here via dialer.DefaultSocketHook.
// Exported doc comments stay ASCII: gomobile copies them into generated Java sources,
// which javac on zh-CN Windows may decode as GBK.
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

// SocketProtector is implemented on the Kotlin side by delegating to VpnService.protect(fd).
// gomobile bind exports it as the Java/Kotlin interface kitecore.SocketProtector.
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

// installSocketHook injects VpnService.protect into mihomo's dialer.
//
// This is the Android data-plane approach shared by FlClash, ClashMetaForAndroid
// and upstream mihomo (dialer.DefaultSocketHook is annotated "in CMFA"):
// the app is NOT excluded via addDisallowedApplication, so every app's traffic
// enters the TUN; sockets created by the core to reach proxies and upstream DNS
// are marked by protect() so they bypass the TUN and use the physical interface.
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

// Start parses configPath and starts mihomo, including the TUN listener, DNS and rules.
// homeDir is the core working directory (geo data, cache.db, logs).
// protector is the Android VpnService.protect callback; pass nil on non-Android.
// Caller polls /version for controller readiness.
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

	if logger == nil {
		if l, err := startFileLogger(absHome); err == nil {
			logger = l
		}
	}
	log.SetLevel(log.INFO)
	installSocketHook(protector)

	cfg, err := executor.ParseWithPath(configPath)
	if err != nil {
		return fmt.Errorf("parse config failed: %w", err)
	}
	// hub.ApplyConfig calls applyRoute (ExternalController) before executor.ApplyConfig
	// (TUN / DNS / rules). Calling executor.ApplyConfig directly skips the REST API.
	hub.ApplyConfig(cfg)
	running = true
	return nil
}

// Stop closes all listeners (including TUN) and terminates active connections.
func Stop() {
	mu.Lock()
	defer mu.Unlock()
	if !running {
		return
	}
	route.ReCreateServer(&route.Config{})
	executor.Shutdown()
	installSocketHook(nil)
	running = false
	if logger != nil {
		logger.Close()
		logger = nil
	}
}

// Version returns the mihomo version string.
func Version() string {
	return constant.Version
}

// ProtectStats returns protect success / failure counters for TUN diagnostics.
func ProtectStats() string {
	return fmt.Sprintf("protect ok=%d fail=%d", protectOK.Load(), protectFail.Load())
}
