package metrics

import "github.com/shirou/gopsutil/v3/process"

type ProcessMetrics struct {
	MemoryBytes int64
	CPUPercent  float64
}

func GetProcessMetrics(proc *process.Process, lastCPUPercent float64) (*ProcessMetrics, error) {
	return getProcessMetricsPlatform(proc, lastCPUPercent)
}
