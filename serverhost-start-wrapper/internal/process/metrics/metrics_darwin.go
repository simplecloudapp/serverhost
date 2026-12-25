//go:build darwin && !cgo

package metrics

import (
	"runtime"

	"serverhost-start-wrapper/internal/messaging"

	"github.com/shirou/gopsutil/v3/process"
)

func getProcessMetricsPlatform(proc *process.Process, lastCPUPercent float64) (*ProcessMetrics, error) {
	metrics := &ProcessMetrics{}

	memInfo, err := proc.MemoryInfo()
	if err != nil {
		return nil, err
	}

	metrics.MemoryBytes = int64(memInfo.RSS)
	messaging.Logger.Printf("DEBUG darwin nocgo: PID %d RSS=%d bytes (%.2f MB) - accurate memory requires native build with cgo",
		proc.Pid, memInfo.RSS, float64(memInfo.RSS)/(1024*1024))

	cpuPercent, err := proc.CPUPercent()
	if err != nil {
		metrics.CPUPercent = lastCPUPercent
	} else {
		metrics.CPUPercent = cpuPercent / float64(runtime.NumCPU())
	}

	return metrics, nil
}
