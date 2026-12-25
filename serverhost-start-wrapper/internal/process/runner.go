package process

import (
	"context"
	"fmt"
	"io"
	"os"
	"os/exec"
	"strings"
	"syscall"
	"time"

	"serverhost-start-wrapper/internal/config"
	"serverhost-start-wrapper/internal/input"
	"serverhost-start-wrapper/internal/messaging"

	"github.com/creack/pty"
	"golang.org/x/term"
)

// Hooks defines callbacks for process lifecycle events.
type Hooks struct {
	OnCommand func(command string)
	OnOutput  func(line string)
	OnStart   func(pid int)
	OnStop    func(exitCode int)
}

// RunWithHooks executes a command with lifecycle hooks and proper process group management.
func RunWithHooks(command string, hooks Hooks, ctx context.Context) error {
	return RunWithHooksAndConfig(command, hooks, ctx, config.DefaultShutdownConfig())
}

// RunWithHooksAndConfig executes a command with lifecycle hooks and custom shutdown configuration.
func RunWithHooksAndConfig(command string, hooks Hooks, ctx context.Context, shutdownCfg config.ShutdownConfig) error {
	cmdParts := strings.Fields(command)
	if len(cmdParts) == 0 {
		return fmt.Errorf("empty command")
	}

	messaging.InternalLogger.Info("Starting command: %s", command)

	// Create process group and cleanup manager
	pg := NewProcessGroup()
	cleanup := NewCleanupGroup()
	defer cleanup.Close()

	// Create and start command in its own process group
	cmd := exec.Command(cmdParts[0], cmdParts[1:]...)
	cmd.Env = os.Environ()

	ptmx, err := pg.Start(cmd)
	if err != nil {
		messaging.InternalLogger.Error("Failed to start process: %v", err)
		return err
	}
	cleanup.Add(func() { ptmx.Close() })

	// Register globally for NATS handlers
	SetActiveGroup(pg)
	cleanup.Add(func() { SetActiveGroup(nil) })

	// Signal forwarding to process group
	signalHandler := NewSignalHandler(
		[]os.Signal{syscall.SIGHUP},
		func(sig os.Signal) {
			if sysSig, ok := sig.(syscall.Signal); ok {
				pg.Signal(sysSig)
			}
		},
	)
	cleanup.Add(signalHandler.Stop)

	// Terminal setup
	if term.IsTerminal(int(os.Stdin.Fd())) {
		setupTerminal(ptmx, cleanup)
	}

	if hooks.OnStart != nil {
		hooks.OnStart(pg.PID())
	}

	setupOutputHandling(ptmx, hooks)

	// Wait for process exit
	done := make(chan error, 1)
	go func() {
		err := cmd.Wait()
		pg.MarkStopped()
		done <- err
	}()

	return handleProcessLifecycle(pg, done, ctx, shutdownCfg, hooks)
}

func setupTerminal(ptmx *os.File, cleanup *CleanupGroup) {
	// SIGWINCH handler for terminal resize
	winchHandler := NewSignalHandler(
		[]os.Signal{syscall.SIGWINCH},
		func(_ os.Signal) { pty.InheritSize(os.Stdin, ptmx) },
	)
	cleanup.Add(winchHandler.Stop)
	winchHandler.Trigger(syscall.SIGWINCH)

	// Raw mode
	if oldState, err := term.MakeRaw(int(os.Stdin.Fd())); err == nil {
		cleanup.Add(func() { term.Restore(int(os.Stdin.Fd()), oldState) })
	}

	// Input interceptor for TAB detection
	interceptor := input.NewInterceptor(os.Stdin, 500*time.Millisecond)
	input.SetInstance(interceptor)
	go io.Copy(ptmx, interceptor)
}

func setupOutputHandling(ptmx *os.File, hooks Hooks) {
	if hooks.OnOutput == nil {
		go io.Copy(os.Stdout, ptmx)
		return
	}

	go func() {
		if err := copyOutput(ptmx, os.Stdout, hooks.OnOutput); err != nil && err != io.EOF {
			messaging.InternalLogger.Warn("Output forwarding stopped: %v", err)
		}
	}()
}

func copyOutput(src io.Reader, stdout io.Writer, onOutput func(string)) error {
	buf := make([]byte, 32*1024)
	collector := newTerminalOutputCollector(onOutput)

	for {
		n, err := src.Read(buf)
		if n > 0 {
			chunk := buf[:n]
			if _, writeErr := stdout.Write(chunk); writeErr != nil {
				return writeErr
			}
			collector.Write(chunk)
		}

		if err != nil {
			if err == io.EOF {
				collector.Flush()
			}
			return err
		}
	}
}

func handleProcessLifecycle(pg *ProcessGroup, done chan error, ctx context.Context, cfg config.ShutdownConfig, hooks Hooks) error {
	select {
	case err := <-done:
		if hooks.OnStop != nil {
			hooks.OnStop(extractExitCode(err))
		}
		return err

	case <-ctx.Done():
		messaging.InternalLogger.Info("Context cancelled, initiating shutdown")
		pg.StartTermination(cfg)

		select {
		case err := <-done:
			if hooks.OnStop != nil {
				hooks.OnStop(extractExitCode(err))
			}
		case <-time.After(cfg.TotalGracePeriod + 5*time.Second):
			messaging.InternalLogger.Warn("Extended timeout reached, force killing")
			pg.ForceKill()
			if hooks.OnStop != nil {
				hooks.OnStop(-1)
			}
		}
		return ctx.Err()
	}
}

func extractExitCode(err error) int {
	if err == nil {
		return 0
	}
	if exitErr, ok := err.(*exec.ExitError); ok {
		return exitErr.ExitCode()
	}
	return 1
}
