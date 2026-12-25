package monitor

import "testing"

func TestStatusMonitorStopIsIdempotent(t *testing.T) {
	monitor := &StatusMonitor{stopCh: make(chan struct{})}

	monitor.Stop()
	monitor.Stop()
	monitor.sendStatus()

	select {
	case <-monitor.stopCh:
	default:
		t.Fatal("expected status monitor to be stopped")
	}
}
