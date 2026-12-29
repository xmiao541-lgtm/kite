package kitecore

import (
	"fmt"
	"os"
	"path/filepath"
	"sync"
	"time"

	"github.com/metacubex/mihomo/common/observable"
	"github.com/metacubex/mihomo/log"
)

// fileLogger 订阅 mihomo 的日志事件，追加写到 <homeDir>/logs/core.log。
// 华为部分 ROM 上应用 logcat 不可见，所以必须有文件日志用于排查。
type fileLogger struct {
	mu   sync.Mutex
	file *os.File
	sub  observable.Subscription[log.Event]
}

func startFileLogger(homeDir string) (*fileLogger, error) {
	dir := filepath.Join(homeDir, "logs")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, err
	}
	f, err := os.OpenFile(filepath.Join(dir, "core.log"), os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0o600)
	if err != nil {
		return nil, err
	}
	l := &fileLogger{file: f}
	l.sub = log.Subscribe()
	go func() {
		for event := range l.sub {
			l.write(event.LogLevel.String(), event.Payload)
		}
	}()
	return l, nil
}

func (l *fileLogger) write(level, message string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.file == nil {
		return
	}
	fmt.Fprintf(l.file, "%s [%s] %s\n", time.Now().Format("15:04:05.000"), level, message)
}

func (l *fileLogger) Close() {
	log.UnSubscribe(l.sub)
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.file != nil {
		_ = l.file.Close()
		l.file = nil
	}
}
