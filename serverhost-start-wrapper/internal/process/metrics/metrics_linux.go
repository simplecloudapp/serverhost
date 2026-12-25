//go:build linux

package metrics

import (
	"runtime"

	"github.com/shirou/gopsutil/v3/process"
)

func getProcessMetricsPlatform(proc *process.Process, lastCPUPercent float64) (*ProcessMetrics, error) {
	metrics := &ProcessMetrics{}

	memInfo, err := proc.MemoryInfo()
	if err != nil {
		return nil, err
	}

	metrics.MemoryBytes = int64(memInfo.RSS)

	cpuPercent, err := proc.CPUPercent()
	if err != nil {
		metrics.CPUPercent = lastCPUPercent
	} else {
		metrics.CPUPercent = cpuPercent / float64(runtime.NumCPU())
	}

	return metrics, nil
}
