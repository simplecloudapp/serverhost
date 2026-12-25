//go:build darwin && cgo

package metrics

/*
#include <mach/mach.h>
#include <mach/task_info.h>

int64_t getPhysFootprint(int pid) {
    task_t task;
    kern_return_t kr = task_for_pid(mach_task_self(), pid, &task);
    if (kr != KERN_SUCCESS) {
        return -1;
    }

    task_vm_info_data_t vm_info;
    mach_msg_type_number_t count = TASK_VM_INFO_COUNT;

    kr = task_info(task, TASK_VM_INFO, (task_info_t)&vm_info, &count);
    mach_port_deallocate(mach_task_self(), task);

    if (kr != KERN_SUCCESS) {
        return -1;
    }

    return (int64_t)vm_info.phys_footprint;
}
*/
import "C"

import (
	"runtime"

	"serverhost-start-wrapper/internal/messaging"

	"github.com/shirou/gopsutil/v3/process"
)

func getProcessMetricsPlatform(proc *process.Process, lastCPUPercent float64) (*ProcessMetrics, error) {
	metrics := &ProcessMetrics{}

	footprint := int64(C.getPhysFootprint(C.int(proc.Pid)))

	if footprint > 0 {
		metrics.MemoryBytes = footprint
		messaging.Logger.Printf("DEBUG darwin cgo: PID %d phys_footprint=%d bytes (%.2f MB)",
			proc.Pid, footprint, float64(footprint)/(1024*1024))
	} else {
		memInfo, err := proc.MemoryInfo()
		if err != nil {
			return nil, err
		}
		metrics.MemoryBytes = int64(memInfo.RSS)
		messaging.Logger.Printf("DEBUG darwin cgo: task_for_pid failed, fallback RSS=%d (%.2f MB)",
			memInfo.RSS, float64(memInfo.RSS)/(1024*1024))
	}

	cpuPercent, err := proc.CPUPercent()
	if err != nil {
		metrics.CPUPercent = lastCPUPercent
	} else {
		metrics.CPUPercent = cpuPercent / float64(runtime.NumCPU())
	}

	return metrics, nil
}
