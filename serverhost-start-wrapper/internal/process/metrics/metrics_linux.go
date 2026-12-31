//go:build linux

package metrics

import (
	"github.com/shirou/gopsutil/v3/process"
)

func readMemoryBytes(proc *process.Process) (int64, error) {
	memInfo, err := proc.MemoryInfo()
	if err != nil {
		return 0, err
	}

	return int64(memInfo.RSS), nil
}
