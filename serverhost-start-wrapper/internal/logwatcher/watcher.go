package logwatcher

import (
	"io"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"serverhost-start-wrapper/internal/messaging"
)

// Common log file locations for different server types
var logFilePatterns = []string{
	"logs/latest.log",        // Vanilla, Paper, Spigot, Fabric, Forge
	"proxy.log.0",            // BungeeCord
	"logs/proxy.log.0",       // Some BungeeCord setups
	"velocity.log",           // Velocity (older)
	"logs/velocity.log",      // Velocity
	"server.log",             // Legacy servers
	"logs/server.log",        // Legacy servers
	"latest.log",             // Some servers put it in root
	"console.log",            // Some custom setups
	"logs/console.log",       // Some custom setups
	"log.txt",                // Simple setups
	"logs/log.txt",           // Simple setups
	"output.log",             // Some wrappers
	"server/logs/latest.log", // Nested server directory
}

// LogWatcher watches a server's log files and streams new content
type LogWatcher struct {
	serverDir    string
	onLine       func(line string)
	stopCh       chan struct{}
	wg           sync.WaitGroup
	mu           sync.Mutex
	currentFile  string
	lastPosition int64
	started      bool
}

// NewLogWatcher creates a new log file watcher for a server directory
func NewLogWatcher(serverDir string, onLine func(line string)) *LogWatcher {
	return &LogWatcher{
		serverDir: serverDir,
		onLine:    onLine,
		stopCh:    make(chan struct{}),
	}
}

// Start begins watching for log files
func (w *LogWatcher) Start() {
	w.mu.Lock()
	if w.started {
		w.mu.Unlock()
		return
	}
	w.started = true
	w.mu.Unlock()

	w.wg.Add(1)
	go w.watchLoop()
}

// Stop stops the log watcher
func (w *LogWatcher) Stop() {
	w.mu.Lock()
	if !w.started {
		w.mu.Unlock()
		return
	}
	w.mu.Unlock()

	close(w.stopCh)
	w.wg.Wait()
}

// watchLoop continuously watches for log file changes
func (w *LogWatcher) watchLoop() {
	defer w.wg.Done()

	ticker := time.NewTicker(100 * time.Millisecond)
	defer ticker.Stop()

	// Initial delay to let server create log files
	initialWait := time.NewTimer(500 * time.Millisecond)
	select {
	case <-initialWait.C:
	case <-w.stopCh:
		initialWait.Stop()
		return
	}

	for {
		select {
		case <-w.stopCh:
			return
		case <-ticker.C:
			w.checkAndReadLogs()
		}
	}
}

// checkAndReadLogs finds the active log file and reads new content
func (w *LogWatcher) checkAndReadLogs() {
	logFile := w.findLogFile()
	if logFile == "" {
		return
	}

	// If log file changed, reset position
	if logFile != w.currentFile {
		messaging.InternalLogger.Info("LogWatcher: Found log file: %s", logFile)
		w.currentFile = logFile
		w.lastPosition = 0
	}

	w.readNewLines()
}

// findLogFile searches for the active log file
func (w *LogWatcher) findLogFile() string {
	for _, pattern := range logFilePatterns {
		// Handle glob patterns
		if strings.Contains(pattern, "*") {
			fullPattern := filepath.Join(w.serverDir, pattern)
			matches, err := filepath.Glob(fullPattern)
			if err == nil && len(matches) > 0 {
				// Return the most recently modified file
				var newest string
				var newestTime time.Time
				for _, match := range matches {
					info, err := os.Stat(match)
					if err == nil && info.ModTime().After(newestTime) {
						newest = match
						newestTime = info.ModTime()
					}
				}
				if newest != "" {
					return newest
				}
			}
			continue
		}

		// Check regular file path
		fullPath := filepath.Join(w.serverDir, pattern)
		if info, err := os.Stat(fullPath); err == nil && !info.IsDir() {
			return fullPath
		}
	}

	return ""
}

// readNewLines reads new lines from the current log file
func (w *LogWatcher) readNewLines() {
	if w.currentFile == "" {
		return
	}

	file, err := os.Open(w.currentFile)
	if err != nil {
		return
	}
	defer file.Close()

	// Get current file size
	info, err := file.Stat()
	if err != nil {
		return
	}

	currentSize := info.Size()

	// If file was truncated (log rotation), reset position
	if currentSize < w.lastPosition {
		messaging.InternalLogger.Info("LogWatcher: Log file was rotated, resetting position")
		w.lastPosition = 0
	}

	// No new content
	if currentSize == w.lastPosition {
		return
	}

	// Seek to last position
	if w.lastPosition > 0 {
		_, err = file.Seek(w.lastPosition, io.SeekStart)
		if err != nil {
			return
		}
	}

	// Read all new content
	newContentSize := currentSize - w.lastPosition
	data := make([]byte, newContentSize)
	n, err := io.ReadFull(file, data)
	if err != nil && err != io.EOF && err != io.ErrUnexpectedEOF {
		return
	}
	data = data[:n]

	// Convert to string and split by newlines
	content := string(data)

	// Find the last complete line (ending with newline)
	lastNewline := strings.LastIndex(content, "\n")
	if lastNewline == -1 {
		// No complete line yet, don't process anything
		return
	}

	// Only process up to the last complete line
	completeContent := content[:lastNewline+1]
	w.lastPosition += int64(len(completeContent))

	// Split into lines and process
	lines := strings.Split(completeContent, "\n")
	for _, line := range lines {
		// Remove carriage return if present (Windows line endings)
		line = strings.TrimRight(line, "\r")

		// Skip empty lines
		if strings.TrimSpace(line) == "" {
			continue
		}

		// Call the handler
		if w.onLine != nil {
			w.onLine(line)
		}
	}
}

// GetCurrentLogFile returns the currently watched log file path
func (w *LogWatcher) GetCurrentLogFile() string {
	w.mu.Lock()
	defer w.mu.Unlock()
	return w.currentFile
}

// IsWatching returns true if currently watching a log file
func (w *LogWatcher) IsWatching() bool {
	w.mu.Lock()
	defer w.mu.Unlock()
	return w.currentFile != ""
}
