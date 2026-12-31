//go:build darwin && !cgo

package metrics

import (
	"serverhost-start-wrapper/internal/messaging"

	"github.com/shirou/gopsutil/v3/process"
)

func readMemoryBytes(proc *process.Process) (int64, error) {
	memInfo, err := proc.MemoryInfo()
	if err != nil {
		return 0, err
	}

	messaging.Logger.Printf("DEBUG darwin nocgo: PID %d RSS=%d bytes (%.2f MB) - accurate memory requires native build with cgo",
		proc.Pid, memInfo.RSS, float64(memInfo.RSS)/(1024*1024))

	return int64(memInfo.RSS), nil
}
