package metrics

import (
	"runtime"
	"time"

	"github.com/shirou/gopsutil/v3/process"
	"golang.org/x/sys/unix"
)

type ProcessMetrics struct {
	MemoryBytes int64
	CPUPercent  float64
}

// ProcessSession measures the started process together with its children and their children, because the started
// process can be a small one that runs the real server as its child. It finds them by their session, which processes
// inherit. Only a process that opens a session of its own is missed, with its children.
type ProcessSession struct {
	leaderPID int32
	// Includes processes that have ended, so that the total never falls when a crashed server is replaced.
	totalCPUSeconds float64
	// Keeps every process ever measured, because one that is missing from a single measurement must not count twice.
	lastCPUSecondsByPID map[int32]float64
}

// NewProcessSession needs the PID of a process that leads its own session, as ProcessGroup.Start ensures.
func NewProcessSession(leaderPID int) *ProcessSession {
	return &ProcessSession{leaderPID: int32(leaderPID), lastCPUSecondsByPID: make(map[int32]float64)}
}

// Measure returns the memory of all running processes and the average CPU usage since the started process began.
//
// The memory is the sum of what each process uses, so memory that processes share counts once for each of them. That
// adds at most the size of all processes but the largest, and nothing for a server with a single process.
//
// It fails only if the started process has ended or the processes can't be listed.
func (s *ProcessSession) Measure() (*ProcessMetrics, error) {
	leader, err := process.NewProcess(s.leaderPID)
	if err != nil {
		return nil, err
	}
	startedAt, err := leader.CreateTime()
	if err != nil {
		return nil, err
	}
	processes, err := findSessionProcesses(s.leaderPID)
	if err != nil {
		return nil, err
	}

	memoryBytes, cpuSecondsByPID := readRunningUsage(processes)
	s.addCPUTime(cpuSecondsByPID)

	age := time.Since(time.UnixMilli(startedAt))
	return &ProcessMetrics{
		MemoryBytes: memoryBytes,
		CPUPercent:  averageCPUPercent(s.totalCPUSeconds, age),
	}, nil
}

// addCPUTime adds what each process has used since the last measurement.
func (s *ProcessSession) addCPUTime(cpuSecondsByPID map[int32]float64) {
	for pid, seconds := range cpuSecondsByPID {
		lastSeconds := s.lastCPUSecondsByPID[pid]
		if seconds < lastSeconds {
			// The CPU time of a process never falls, so this is a new process with a reused PID.
			lastSeconds = 0
		}
		s.totalCPUSeconds += seconds - lastSeconds
		s.lastCPUSecondsByPID[pid] = seconds
	}
}

func averageCPUPercent(cpuSeconds float64, age time.Duration) float64 {
	if age <= 0 {
		return 0
	}
	return 100 * cpuSeconds / age.Seconds() / float64(runtime.NumCPU())
}

// readRunningUsage leaves out processes that can't be read, usually because they have ended since they were found.
func readRunningUsage(processes []*process.Process) (memoryBytes int64, cpuSecondsByPID map[int32]float64) {
	cpuSecondsByPID = make(map[int32]float64)
	for _, proc := range processes {
		processMemoryBytes, cpuSeconds, err := readUsage(proc)
		if err != nil {
			continue
		}
		memoryBytes += processMemoryBytes
		cpuSecondsByPID[proc.Pid] = cpuSeconds
	}
	return memoryBytes, cpuSecondsByPID
}

func readUsage(proc *process.Process) (memoryBytes int64, cpuSeconds float64, err error) {
	memoryBytes, err = readMemoryBytes(proc)
	if err != nil {
		return 0, 0, err
	}
	cpuTimes, err := proc.Times()
	if err != nil {
		return 0, 0, err
	}
	return memoryBytes, cpuTimes.Total(), nil
}

func findSessionProcesses(leaderPID int32) ([]*process.Process, error) {
	pids, err := process.Pids()
	if err != nil {
		return nil, err
	}

	var processes []*process.Process
	for _, pid := range pids {
		sessionID, err := unix.Getsid(int(pid))
		if err != nil {
			// It ended after the PIDs were listed.
			continue
		}
		if sessionID == int(leaderPID) {
			processes = append(processes, &process.Process{Pid: pid})
		}
	}
	return processes, nil
}
