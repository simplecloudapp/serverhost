package process

import (
	"errors"
	"fmt"
	"os"
	"os/exec"
	"sync"
	"syscall"
	"time"

	"serverhost-start-wrapper/internal/config"
	"serverhost-start-wrapper/internal/messaging"

	"github.com/creack/pty"
)

// ProcessGroup manages a process and all its descendants as a single unit.
// It ensures that when the main process is terminated, all child processes
// are also properly cleaned up to prevent orphaned processes.
type ProcessGroup struct {
	mu          sync.RWMutex
	cmd         *exec.Cmd
	pty         *os.File
	pgid        int
	started     bool
	terminating bool
	stopped     bool
}

// NewProcessGroup creates a new process group manager.
func NewProcessGroup() *ProcessGroup {
	return &ProcessGroup{}
}

// Start initializes and starts the command in a new process group.
// The command becomes the process group leader, allowing us to signal
// all descendant processes at once.
func (pg *ProcessGroup) Start(cmd *exec.Cmd) (*os.File, error) {
	pg.mu.Lock()
	defer pg.mu.Unlock()

	if pg.started {
		return nil, errors.New("process group already started")
	}

	// Note: We don't set Setpgid here because pty.Start() already calls Setsid()
	// which makes the child a session leader (and thus also a process group leader).
	// The child's PGID will equal its PID.
	ptmx, err := pty.Start(cmd)
	if err != nil {
		return nil, fmt.Errorf("failed to start process with pty: %w", err)
	}

	pg.cmd = cmd
	pg.pty = ptmx
	pg.pgid = cmd.Process.Pid
	pg.started = true

	messaging.InternalLogger.Info("Process group started: PID=%d, PGID=%d", cmd.Process.Pid, pg.pgid)
	return ptmx, nil
}

// Signal sends a signal to the entire process group.
func (pg *ProcessGroup) Signal(sig syscall.Signal) error {
	pg.mu.RLock()
	defer pg.mu.RUnlock()
	return pg.signalLocked(sig)
}

// signalLocked sends a signal. Caller must hold at least a read lock.
func (pg *ProcessGroup) signalLocked(sig syscall.Signal) error {
	if !pg.started || pg.cmd == nil || pg.cmd.Process == nil {
		return errors.New("process group not running")
	}

	// Negative PGID targets the entire process group
	if err := syscall.Kill(-pg.pgid, sig); err != nil {
		messaging.InternalLogger.Warn("Group signal failed (pgid=%d), falling back to direct signal: %v", pg.pgid, err)
		return pg.cmd.Process.Signal(sig)
	}
	return nil
}

// GracefulStop sends console commands to gracefully stop Minecraft servers.
func (pg *ProcessGroup) GracefulStop() error {
	pg.mu.RLock()
	ptyFile := pg.pty
	pg.mu.RUnlock()

	if ptyFile == nil {
		return errors.New("no PTY available for graceful stop")
	}

	// Send "end" for BungeeCord/Waterfall/Velocity proxies
	// Send "stop" for Paper/Spigot/Vanilla servers
	commands := []string{"end\n", "stop\n"}
	written := false
	var lastErr error
	for _, command := range commands {
		if _, err := ptyFile.Write([]byte(command)); err != nil {
			lastErr = err
			messaging.InternalLogger.Warn("Failed to write stop command %q to PTY: %v", command[:len(command)-1], err)
			continue
		}
		written = true
	}

	if !written {
		return fmt.Errorf("failed to write stop commands to PTY: %w", lastErr)
	}

	messaging.InternalLogger.Info("Sent stop commands via PTY")
	return nil
}

// StartTermination starts the shutdown sequence once. Repeated calls join the
// existing sequence instead of sending more commands or resetting its timeout.
func (pg *ProcessGroup) StartTermination(cfg config.ShutdownConfig) bool {
	if !pg.beginTermination() {
		return false
	}

	go func() {
		if err := pg.terminate(cfg); err != nil {
			messaging.InternalLogger.Error("Process termination failed: %v", err)
		}
	}()
	return true
}

func (pg *ProcessGroup) beginTermination() bool {
	pg.mu.Lock()
	defer pg.mu.Unlock()
	if !pg.started || pg.terminating || pg.stopped {
		return false
	}
	pg.terminating = true
	return true
}

func (pg *ProcessGroup) terminate(cfg config.ShutdownConfig) error {
	deadline := time.Now().Add(cfg.TotalGracePeriod)

	// Phase 1: Console commands
	consoleErr := pg.GracefulStop()
	if consoleErr != nil {
		messaging.InternalLogger.Warn("Graceful stop commands failed: %v", consoleErr)
	} else if pg.waitForExit(phaseTimeout(cfg.ConsoleCommandWait, deadline)) {
		messaging.InternalLogger.Info("Process exited after console commands")
		return nil
	}

	// Phase 2: SIGINT
	if !pg.IsRunning() {
		return nil
	}
	if err := pg.Signal(syscall.SIGINT); err != nil {
		messaging.InternalLogger.Warn("Failed to send SIGINT to process group: %v", err)
	}
	if pg.waitForExit(phaseTimeout(cfg.SignalEscalationInterval, deadline)) {
		messaging.InternalLogger.Info("Process exited after SIGINT")
		return nil
	}

	// Phase 3: SIGTERM
	if err := pg.Signal(syscall.SIGTERM); err != nil {
		messaging.InternalLogger.Warn("Failed to send SIGTERM to process group: %v", err)
	}
	if pg.waitForExit(time.Until(deadline)) {
		messaging.InternalLogger.Info("Process exited after SIGTERM")
		return nil
	}

	// Phase 4: SIGKILL
	messaging.InternalLogger.Warn("Graceful shutdown failed, sending SIGKILL")
	return pg.Signal(syscall.SIGKILL)
}

// ForceKill immediately kills the entire process group with SIGKILL.
func (pg *ProcessGroup) ForceKill() error {
	pg.mu.Lock()
	pg.terminating = true
	pg.mu.Unlock()

	messaging.InternalLogger.Warn("Force killing process group")
	return pg.Signal(syscall.SIGKILL)
}

// IsTerminating returns true once a shutdown sequence has started.
func (pg *ProcessGroup) IsTerminating() bool {
	pg.mu.RLock()
	defer pg.mu.RUnlock()
	return pg.terminating && !pg.stopped
}

// IsRunning returns true if the process is still running.
func (pg *ProcessGroup) IsRunning() bool {
	pg.mu.RLock()
	defer pg.mu.RUnlock()

	if !pg.started || pg.cmd == nil || pg.cmd.Process == nil {
		return false
	}
	return pg.cmd.Process.Signal(syscall.Signal(0)) == nil
}

// waitForExit polls for process exit within the given duration.
func (pg *ProcessGroup) waitForExit(timeout time.Duration) bool {
	if !pg.IsRunning() {
		return true
	}
	if timeout <= 0 {
		return false
	}

	deadline := time.Now().Add(timeout)
	for time.Now().Before(deadline) {
		if !pg.IsRunning() {
			return true
		}
		time.Sleep(100 * time.Millisecond)
	}
	return !pg.IsRunning()
}

func phaseTimeout(requested time.Duration, deadline time.Time) time.Duration {
	remaining := time.Until(deadline)
	if remaining <= 0 || requested <= 0 {
		return 0
	}
	if requested < remaining {
		return requested
	}
	return remaining
}

// Cmd returns the underlying exec.Cmd.
func (pg *ProcessGroup) Cmd() *exec.Cmd {
	pg.mu.RLock()
	defer pg.mu.RUnlock()
	return pg.cmd
}

// Pty returns the PTY file descriptor.
func (pg *ProcessGroup) Pty() *os.File {
	pg.mu.RLock()
	defer pg.mu.RUnlock()
	return pg.pty
}

// PID returns the process ID, or 0 if not started.
func (pg *ProcessGroup) PID() int {
	pg.mu.RLock()
	defer pg.mu.RUnlock()
	if pg.cmd != nil && pg.cmd.Process != nil {
		return pg.cmd.Process.Pid
	}
	return 0
}

// PGID returns the process group ID, or 0 if not started.
func (pg *ProcessGroup) PGID() int {
	pg.mu.RLock()
	defer pg.mu.RUnlock()
	return pg.pgid
}

// MarkStopped marks the process group as stopped without sending signals.
func (pg *ProcessGroup) MarkStopped() {
	pg.mu.Lock()
	defer pg.mu.Unlock()
	pg.stopped = true
}
