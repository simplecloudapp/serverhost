package process

import (
	"os"
	"os/exec"
	"sync"

	"serverhost-start-wrapper/internal/config"
	"serverhost-start-wrapper/internal/messaging"
)

// activeGroup holds the currently running process group.
var (
	activeGroup        *ProcessGroup
	activeGroupMu      sync.RWMutex
	childStopRequested bool
)

// SetActiveGroup sets the currently active process group.
func SetActiveGroup(pg *ProcessGroup) {
	activeGroupMu.Lock()
	activeGroup = pg
	if pg == nil {
		childStopRequested = false
		activeGroupMu.Unlock()
		return
	}
	shouldStop := childStopRequested
	activeGroupMu.Unlock()

	if shouldStop {
		if pg.StartTermination(config.DefaultShutdownConfig()) {
			messaging.InternalLogger.Info("Started pending child process shutdown")
		}
	}
}

// GetActiveGroup returns the currently active process group.
func GetActiveGroup() *ProcessGroup {
	activeGroupMu.RLock()
	defer activeGroupMu.RUnlock()
	return activeGroup
}

// GetCurrentCmd returns the underlying exec.Cmd for the active process.
func GetCurrentCmd() *exec.Cmd {
	if pg := GetActiveGroup(); pg != nil {
		return pg.Cmd()
	}
	return nil
}

// GetCurrentPty returns the PTY file descriptor for the active process.
func GetCurrentPty() *os.File {
	if pg := GetActiveGroup(); pg != nil {
		return pg.Pty()
	}
	return nil
}

// StopChildProcess starts the bounded shutdown sequence for the child process.
func StopChildProcess() {
	activeGroupMu.Lock()
	childStopRequested = true
	pg := activeGroup
	activeGroupMu.Unlock()

	if pg != nil {
		if pg.StartTermination(config.DefaultShutdownConfig()) {
			messaging.InternalLogger.Info("Started bounded child process shutdown")
			return
		}
		messaging.InternalLogger.Info("Child process shutdown is already in progress or complete")
		return
	}
	messaging.InternalLogger.Info("Child process shutdown requested before process registration")
}

// ForceKillChildProcess immediately kills the entire process group.
func ForceKillChildProcess() {
	if pg := GetActiveGroup(); pg != nil {
		pg.ForceKill()
	}
}

// IsChildProcessRunning returns true if the child process is still running.
func IsChildProcessRunning() bool {
	if pg := GetActiveGroup(); pg != nil {
		return pg.IsRunning()
	}
	return false
}

// IsChildProcessStopping returns true if the active child is shutting down.
func IsChildProcessStopping() bool {
	activeGroupMu.RLock()
	pg := activeGroup
	stopRequested := childStopRequested
	activeGroupMu.RUnlock()

	if pg == nil {
		return stopRequested
	}
	return pg.IsTerminating() || (stopRequested && pg.IsRunning())
}

// DetermineStopReason returns a string indicating why the process stopped.
func DetermineStopReason(crashed bool) string {
	if crashed {
		return "PROCESS_CRASHED"
	}
	return "PROCESS_EXITED"
}
