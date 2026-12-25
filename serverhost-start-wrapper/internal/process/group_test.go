package process

import (
	"context"
	"errors"
	"os/exec"
	"testing"
	"time"

	"serverhost-start-wrapper/internal/config"
)

func TestStartTerminationRunsOnlyOnce(t *testing.T) {
	pg, cmd := startTestProcess(t, "trap '' INT TERM; while :; do sleep 1; done")
	cfg := config.ShutdownConfig{
		TotalGracePeriod:         300 * time.Millisecond,
		ConsoleCommandWait:       100 * time.Millisecond,
		SignalEscalationInterval: 75 * time.Millisecond,
	}

	if !pg.StartTermination(cfg) {
		t.Fatal("expected the first termination request to start shutdown")
	}
	time.Sleep(150 * time.Millisecond)
	if pg.StartTermination(cfg) {
		t.Fatal("expected the second termination request to join the existing shutdown")
	}
	if !pg.IsTerminating() {
		t.Fatal("expected process group to report that it is terminating")
	}

	waitForTestProcess(t, pg, cmd, 2*time.Second)
}

func TestStopRequestedBeforeProcessRegistrationIsNotLost(t *testing.T) {
	SetActiveGroup(nil)
	StopChildProcess()
	if !IsChildProcessStopping() {
		t.Fatal("expected pending stop request to be tracked")
	}

	pg, cmd := startTestProcess(t, `while IFS= read -r line; do [ "$line" = "stop" ] && exit 0; done`)
	SetActiveGroup(pg)
	t.Cleanup(func() {
		SetActiveGroup(nil)
	})

	waitForTestProcess(t, pg, cmd, 2*time.Second)
}

func TestContextCancellationUsesGracefulShutdownSequence(t *testing.T) {
	SetActiveGroup(nil)
	ctx, cancel := context.WithCancel(context.Background())
	started := make(chan struct{})
	done := make(chan error, 1)
	cfg := config.ShutdownConfig{
		TotalGracePeriod:         400 * time.Millisecond,
		ConsoleCommandWait:       150 * time.Millisecond,
		SignalEscalationInterval: 100 * time.Millisecond,
	}

	go func() {
		done <- RunWithHooksAndConfig("/bin/sleep 30", Hooks{
			OnStart: func(_ int) {
				close(started)
			},
		}, ctx, cfg)
	}()

	select {
	case <-started:
	case <-time.After(2 * time.Second):
		cancel()
		t.Fatal("child process did not start")
	}

	shutdownStarted := time.Now()
	cancel()
	select {
	case err := <-done:
		if !errors.Is(err, context.Canceled) {
			t.Fatalf("expected context cancellation, got %v", err)
		}
		if time.Since(shutdownStarted) < 100*time.Millisecond {
			t.Fatal("context cancellation bypassed the graceful shutdown phase")
		}
	case <-time.After(2 * time.Second):
		t.Fatal("graceful context shutdown did not complete")
	}
}

func startTestProcess(t *testing.T, script string) (*ProcessGroup, *exec.Cmd) {
	t.Helper()

	pg := NewProcessGroup()
	cmd := exec.Command("/bin/sh", "-c", script)
	ptmx, err := pg.Start(cmd)
	if err != nil {
		t.Fatalf("failed to start test process: %v", err)
	}

	t.Cleanup(func() {
		ptmx.Close()
		if pg.IsRunning() {
			pg.ForceKill()
			cmd.Wait()
		}
	})
	return pg, cmd
}

func waitForTestProcess(t *testing.T, pg *ProcessGroup, cmd *exec.Cmd, timeout time.Duration) {
	t.Helper()

	done := make(chan error, 1)
	go func() {
		err := cmd.Wait()
		pg.MarkStopped()
		done <- err
	}()

	select {
	case <-done:
		if pg.IsRunning() {
			t.Fatal("expected process group to be stopped")
		}
	case <-time.After(timeout):
		pg.ForceKill()
		<-done
		t.Fatalf("process did not stop within %v", timeout)
	}
}
