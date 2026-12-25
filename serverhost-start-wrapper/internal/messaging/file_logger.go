package messaging

import (
	"fmt"
	"os"
	"path/filepath"
	"sync"
	"time"
)

type FileLogger struct {
	mu       sync.Mutex
	file     *os.File
	filePath string
}

var InternalLogger *FileLogger

func InitFileLogger(logsDir string) error {
	if err := os.MkdirAll(logsDir, 0755); err != nil {
		return fmt.Errorf("failed to create logs directory: %w", err)
	}

	timestamp := time.Now().Format("2006-01-02_15-04-05")
	filename := fmt.Sprintf("wrapper_%s.log", timestamp)
	filePath := filepath.Join(logsDir, filename)

	file, err := os.OpenFile(filePath, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0644)
	if err != nil {
		return fmt.Errorf("failed to open log file: %w", err)
	}

	InternalLogger = &FileLogger{
		file:     file,
		filePath: filePath,
	}

	InternalLogger.Info("Internal file logger initialized at %s", filePath)
	return nil
}

func (l *FileLogger) log(level, format string, v ...interface{}) {
	if l == nil || l.file == nil {
		return
	}

	l.mu.Lock()
	defer l.mu.Unlock()

	timestamp := time.Now().Format("2006-01-02 15:04:05.000")
	message := fmt.Sprintf(format, v...)
	logLine := fmt.Sprintf("[%s] [%s] %s\n", timestamp, level, message)

	l.file.WriteString(logLine)
	l.file.Sync()
}

func (l *FileLogger) Info(format string, v ...interface{}) {
	l.log("INFO", format, v...)
}

func (l *FileLogger) Debug(format string, v ...interface{}) {
	l.log("DEBUG", format, v...)
}

func (l *FileLogger) Warn(format string, v ...interface{}) {
	l.log("WARN", format, v...)
}

func (l *FileLogger) Error(format string, v ...interface{}) {
	l.log("ERROR", format, v...)
}

func (l *FileLogger) Close() {
	if l == nil || l.file == nil {
		return
	}

	l.mu.Lock()
	defer l.mu.Unlock()

	l.file.Sync()
	l.file.Close()
}
