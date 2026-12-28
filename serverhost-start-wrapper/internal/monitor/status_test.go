package monitor

import (
	"testing"

	"serverhost-start-wrapper/internal/ping"
)

func TestStatusMonitorStopIsIdempotent(t *testing.T) {
	monitor := &StatusMonitor{stopCh: make(chan struct{})}

	monitor.Stop()
	monitor.Stop()
	monitor.sendStatus(ping.Result{})

	select {
	case <-monitor.stopCh:
	default:
		t.Fatal("expected status monitor to be stopped")
	}
}
