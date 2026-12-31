package metrics

import (
	"bufio"
	"fmt"
	"math"
	"os"
	"os/exec"
	"runtime"
	"strconv"
	"strings"
	"syscall"
	"testing"
	"time"

	"serverhost-start-wrapper/internal/messaging"

	"github.com/shirou/gopsutil/v3/process"
)

const (
	roleVariable = "METRICS_TEST_ROLE"
	watcherRole  = "watcher"
	serverRole   = "server"

	serverMemoryBytes = 128 * 1024 * 1024
	serverCPUTime     = 300 * time.Millisecond
)

// The tests start this test binary again as the processes they measure.
func TestMain(m *testing.M) {
	switch os.Getenv(roleVariable) {
	case watcherRole:
		runWatcher()
	case serverRole:
		runServer()
	default:
		// Measuring on macOS writes to this logger.
		messaging.InitLogger(&messaging.ConnectionManager{}, "network1", "server1")
		os.Exit(m.Run())
	}
}

// runWatcher starts the server again whenever it ends. The shell in between makes the server a grandchild. Without
// the exit, some shells replace themselves with the server.
func runWatcher() {
	for {
		server := exec.Command("/bin/sh", "-c", `"$0"; exit`, os.Args[0])
		server.Env = append(os.Environ(), roleVariable+"="+serverRole)
		server.Stdout = os.Stdout
		if err := server.Start(); err != nil {
			panic(err)
		}
		_ = server.Wait()
	}
}

// runServer uses CPU time and memory, prints its PID and then idles.
func runServer() {
	for usedCPUTime() < serverCPUTime {
	}
	memory := make([]byte, serverMemoryBytes)
	for i := range memory {
		memory[i] = 1
	}
	fmt.Println(os.Getpid())
	time.Sleep(time.Hour)
	runtime.KeepAlive(memory)
}

func usedCPUTime() time.Duration {
	var usage syscall.Rusage
	if err := syscall.Getrusage(syscall.RUSAGE_SELF, &usage); err != nil {
		panic(err)
	}
	return time.Duration(usage.Utime.Nano() + usage.Stime.Nano())
}

func TestProcessesBelowStartedProcessAreMeasured(t *testing.T) {
	watcherPID, serverPIDs := startRole(t, watcherRole)
	serverPID := awaitPID(t, serverPIDs)

	measured := measure(t, NewProcessSession(watcherPID))

	watcherMemoryBytes, watcherCPUPercent := measureAlone(t, watcherPID)
	childMemoryBytes, _ := measureAlone(t, serverPID)
	if watcherMemoryBytes >= serverMemoryBytes {
		t.Fatalf("expected the watcher to be smaller than the server, but it uses %d bytes", watcherMemoryBytes)
	}
	assertClose(t, "memory", float64(measured.MemoryBytes), float64(watcherMemoryBytes+childMemoryBytes))
	if measured.CPUPercent <= watcherCPUPercent {
		t.Fatalf("expected more than the watcher's CPU usage of %f%%, got %f%%", watcherCPUPercent, measured.CPUPercent)
	}
}

func TestReplacedChildKeepsMeasurementsSteady(t *testing.T) {
	watcherPID, serverPIDs := startRole(t, watcherRole)
	crashedPID := awaitPID(t, serverPIDs)
	session := NewProcessSession(watcherPID)
	measure(t, session)
	cpuSecondsBeforeCrash := session.totalCPUSeconds

	if err := syscall.Kill(crashedPID, syscall.SIGKILL); err != nil {
		t.Fatal(err)
	}
	replacementPID := measureUntilNextPID(t, session, serverPIDs)
	if replacementPID == crashedPID {
		t.Fatal("expected the server to be replaced by a new process")
	}

	measured := measure(t, session)
	watcherMemoryBytes, _ := measureAlone(t, watcherPID)
	replacementMemoryBytes, _ := measureAlone(t, replacementPID)
	assertClose(t, "memory", float64(measured.MemoryBytes), float64(watcherMemoryBytes+replacementMemoryBytes))
	// Linux counts CPU time in steps of 10 ms.
	addedCPUSeconds := session.totalCPUSeconds - cpuSecondsBeforeCrash
	if addedCPUSeconds < serverCPUTime.Seconds()-0.05 {
		t.Fatalf("expected the replacement's CPU time on top of the crashed server's, got %f s more", addedCPUSeconds)
	}
}

func TestSingleProcessIsMeasuredAsBefore(t *testing.T) {
	serverPID, readyPIDs := startRole(t, serverRole)
	awaitPID(t, readyPIDs)

	measured := measure(t, NewProcessSession(serverPID))

	memoryBytes, cpuPercent := measureAlone(t, serverPID)
	assertClose(t, "memory", float64(measured.MemoryBytes), float64(memoryBytes))
	assertClose(t, "CPU usage", measured.CPUPercent, cpuPercent)
}

func TestEndedProcessIsLeftOut(t *testing.T) {
	ended := exec.Command("/bin/sh", "-c", "exit")
	if err := ended.Run(); err != nil {
		t.Fatal(err)
	}
	endedPID := int32(ended.Process.Pid)
	runningPID := int32(os.Getpid())

	memoryBytes, cpuSecondsByPID := readRunningUsage([]*process.Process{{Pid: endedPID}, {Pid: runningPID}})

	if memoryBytes == 0 {
		t.Fatal("expected the memory of the running process")
	}
	if _, measured := cpuSecondsByPID[runningPID]; !measured || len(cpuSecondsByPID) != 1 {
		t.Fatalf("expected only the running process, got %v", cpuSecondsByPID)
	}
}

func TestProcessMissingOnceCountsOnce(t *testing.T) {
	session := NewProcessSession(1)

	session.addCPUTime(map[int32]float64{1: 1, 2: 50})
	session.addCPUTime(map[int32]float64{1: 1})
	session.addCPUTime(map[int32]float64{1: 1, 2: 51})

	if session.totalCPUSeconds != 52 {
		t.Fatalf("expected 52 s, got %f s", session.totalCPUSeconds)
	}
}

func TestProcessWithReusedPIDAddsItsWholeCPUTime(t *testing.T) {
	session := NewProcessSession(1)

	session.addCPUTime(map[int32]float64{1: 1, 2: 50})
	session.addCPUTime(map[int32]float64{1: 1, 2: 3})

	if session.totalCPUSeconds != 54 {
		t.Fatalf("expected 54 s, got %f s", session.totalCPUSeconds)
	}
}

// startRole returns the PID of the started process, and the PID of each server once it uses its CPU time and memory.
func startRole(t *testing.T, role string) (int, <-chan int) {
	t.Helper()
	command := exec.Command(os.Args[0])
	command.Env = append(os.Environ(), roleVariable+"="+role)
	// As ProcessGroup.Start does. It is also a group of its own, so that the cleanup ends the children too.
	command.SysProcAttr = &syscall.SysProcAttr{Setsid: true}
	output, err := command.StdoutPipe()
	if err != nil {
		t.Fatal(err)
	}
	if err := command.Start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		_ = syscall.Kill(-command.Process.Pid, syscall.SIGKILL)
		_ = command.Wait()
	})

	serverPIDs := make(chan int, 10)
	go func() {
		lines := bufio.NewScanner(output)
		for lines.Scan() {
			pid, err := strconv.Atoi(strings.TrimSpace(lines.Text()))
			if err != nil {
				t.Errorf("unexpected output of the server: %v", err)
				return
			}
			serverPIDs <- pid
		}
	}()
	return command.Process.Pid, serverPIDs
}

func awaitPID(t *testing.T, serverPIDs <-chan int) int {
	t.Helper()
	select {
	case pid := <-serverPIDs:
		return pid
	case <-time.After(20 * time.Second):
		t.Fatal("the server did not start")
		return 0
	}
}

// measureUntilNextPID fails if a measurement fails or the CPU time falls while the server is replaced.
func measureUntilNextPID(t *testing.T, session *ProcessSession, serverPIDs <-chan int) int {
	t.Helper()
	deadline := time.Now().Add(20 * time.Second)
	for time.Now().Before(deadline) {
		lastCPUSeconds := session.totalCPUSeconds
		measure(t, session)
		if session.totalCPUSeconds < lastCPUSeconds {
			t.Fatalf("the CPU time fell from %f s to %f s", lastCPUSeconds, session.totalCPUSeconds)
		}

		select {
		case pid := <-serverPIDs:
			return pid
		default:
		}
	}
	t.Fatal("the server was not replaced")
	return 0
}

func measure(t *testing.T, session *ProcessSession) *ProcessMetrics {
	t.Helper()
	measured, err := session.Measure()
	if err != nil {
		t.Fatal(err)
	}
	return measured
}

// measureAlone measures only the process itself, without its children.
func measureAlone(t *testing.T, pid int) (memoryBytes int64, cpuPercent float64) {
	t.Helper()
	proc, err := process.NewProcess(int32(pid))
	if err != nil {
		t.Fatal(err)
	}
	memoryBytes, err = readMemoryBytes(proc)
	if err != nil {
		t.Fatal(err)
	}
	cpuPercent, err = proc.CPUPercent()
	if err != nil {
		t.Fatal(err)
	}
	return memoryBytes, cpuPercent / float64(runtime.NumCPU())
}

func assertClose(t *testing.T, name string, actual, expected float64) {
	t.Helper()
	if math.Abs(actual-expected) > expected*0.1 {
		t.Fatalf("expected a %s of about %f, got %f", name, expected, actual)
	}
}
