package monitor

import (
	"context"
	"fmt"
	"sync"
	"time"

	controllerv2 "buf.build/gen/go/simplecloud/controller/protocolbuffers/go/simplecloud/controller/v2"
	"github.com/golang/protobuf/proto"
	"github.com/shirou/gopsutil/v3/process"

	"serverhost-start-wrapper/internal/messaging"
	"serverhost-start-wrapper/internal/ping"
	"serverhost-start-wrapper/internal/process/metrics"
)

type StatusMonitor struct {
	connManager    *messaging.ConnectionManager
	serverPinger   *ping.ServerPinger
	networkId      string
	serverId       string
	serverAddress  string
	startTime      time.Time
	stopCh         chan struct{}
	stopOnce       sync.Once
	childPid       int
	maxMemoryBytes int64
	lastCPUPercent float64
	proc           *process.Process
	stopProcess    func()
}

func NewStatusMonitor(connManager *messaging.ConnectionManager, networkId, serverId, serverAddress string, childPid int, maxMemoryBytes int64, stopProcess func()) *StatusMonitor {
	proc, _ := process.NewProcess(int32(childPid))
	messaging.Logger.Printf("Initializing StatusMonitor: childPid=%d, maxMemoryBytes=%d (%.2f GB)",
		childPid, maxMemoryBytes, float64(maxMemoryBytes)/(1024*1024*1024))
	return &StatusMonitor{
		connManager:    connManager,
		serverPinger:   ping.NewServerPinger(),
		networkId:      networkId,
		serverId:       serverId,
		serverAddress:  serverAddress,
		startTime:      time.Now(),
		stopCh:         make(chan struct{}),
		childPid:       childPid,
		maxMemoryBytes: maxMemoryBytes,
		proc:           proc,
		stopProcess:    stopProcess,
	}
}

func (m *StatusMonitor) Start() {
	messaging.Logger.Printf("Starting server status monitor for server %s at address %s", m.serverId, m.serverAddress)

	ticker := time.NewTicker(5 * time.Second)
	defer ticker.Stop()

	m.sendStatus()

	for {
		select {
		case <-ticker.C:
			m.sendStatus()
		case <-m.stopCh:
			messaging.Logger.Printf("Stopping server status monitor for server %s", m.serverId)
			return
		}
	}
}

func (m *StatusMonitor) Stop() {
	m.stopOnce.Do(func() {
		close(m.stopCh)
	})
}

func (m *StatusMonitor) sendStatus() {
	select {
	case <-m.stopCh:
		return
	default:
	}

	now := time.Now()

	event := &controllerv2.ServerStatusEvent{
		ServerId:      m.serverId,
		Timestamp:     now.UnixNano() / int64(time.Millisecond),
		UptimeSeconds: int64(now.Sub(m.startTime).Seconds()),
	}

	if m.proc == nil {
		var err error
		m.proc, err = process.NewProcess(int32(m.childPid))
		if err != nil {
			messaging.Logger.Printf("Failed to get process %d: %v", m.childPid, err)
			event.MemoryUsedBytes = 0
			event.MemoryTotalBytes = m.maxMemoryBytes
			event.MemoryUsagePercent = 0.0
			event.CpuUsagePercent = 0.0
		}
	}

	if m.proc != nil {
		procMetrics, err := metrics.GetProcessMetrics(m.proc, m.lastCPUPercent)
		if err != nil {
			messaging.Logger.Printf("Failed to get process metrics for PID %d: %v", m.childPid, err)
			event.MemoryUsedBytes = 0
			event.MemoryTotalBytes = m.maxMemoryBytes
			event.MemoryUsagePercent = 0.0
			event.CpuUsagePercent = m.lastCPUPercent
		} else {
			event.MemoryUsedBytes = procMetrics.MemoryBytes
			event.MemoryTotalBytes = m.maxMemoryBytes
			event.CpuUsagePercent = procMetrics.CPUPercent
			m.lastCPUPercent = procMetrics.CPUPercent

			if m.maxMemoryBytes > 0 {
				event.MemoryUsagePercent = float64(procMetrics.MemoryBytes) / float64(m.maxMemoryBytes) * 100
			}
		}
	}

	pingStatus := &controllerv2.PingStatus{
		Successful: false,
	}

	startTime := time.Now()
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()

	response, err := m.serverPinger.Ping(ctx, m.serverAddress)
	latency := time.Since(startTime)

	if err != nil {
		messaging.Logger.Printf("Failed to ping server %s: %v", m.serverId, err)
		if messaging.InternalLogger != nil {
			messaging.InternalLogger.Error("Failed to ping server %s at %s: %v", m.serverId, m.serverAddress, err)
		}
	} else {
		var serverType controllerv2.PingServerType
		switch response.ServerType {
		case ping.ServerTypeJava:
			serverType = controllerv2.PingServerType_PING_SERVER_TYPE_JAVA
		case ping.ServerTypeBedrock:
			serverType = controllerv2.PingServerType_PING_SERVER_TYPE_BEDROCK
		default:
			serverType = controllerv2.PingServerType_PING_SERVER_TYPE_UNSPECIFIED
		}

		playerNames := make([]string, 0)
		if response.Players.Sample != nil {
			for _, player := range response.Players.Sample {
				playerNames = append(playerNames, player.Name)
			}
		}

		pingStatus = &controllerv2.PingStatus{
			Successful:  true,
			LatencyMs:   int32(latency.Milliseconds()),
			ServerType:  serverType,
			Motd:        response.Description.Text,
			PlayerCount: int32(response.Players.Online),
			MaxPlayers:  int32(response.Players.Max),
			PlayerNames: playerNames,
			Favicon:     response.Favicon,
		}

		if response.Version != nil {
			pingStatus.VersionName = response.Version.Name
			pingStatus.VersionProtocol = int32(response.Version.Protocol)
		}
	}

	event.Ping = pingStatus

	protoData, err := proto.Marshal(event)
	if err != nil {
		messaging.Logger.Printf("Failed to marshal server status event: %v", err)
		return
	}

	subject := fmt.Sprintf("%s.server.%s.status", m.networkId, m.serverId)

	natsConn := m.connManager.GetConnection()
	if !messaging.IsConnectionHealthy(natsConn) {
		if !messaging.Shutdown.IsShuttingDown() {
			messaging.Logger.Printf("Skipping server status publish - connection not healthy (status: %v)", natsConn.Status())
		}
		return
	}

	msg, err := natsConn.Request(subject, protoData, 5*time.Second)
	if err != nil {
		if !messaging.Shutdown.IsShuttingDown() {
			messaging.Logger.Printf("Failed to send server status (status: %v): %v", natsConn.Status(), err)
		}
		return
	}

	ack := &controllerv2.StatusAcknowledgment{}
	if err := proto.Unmarshal(msg.Data, ack); err != nil {
		messaging.Logger.Printf("Failed to unmarshal status acknowledgment: %v", err)
		return
	}

	if !ack.Accepted {
		messaging.StderrPrintf("[Start-Wrapper] Server status for %s was not accepted by controller. Stopping child process.", m.serverId)
		m.Stop()
		if m.stopProcess != nil {
			m.stopProcess()
		}
		return
	}

	messaging.Logger.Printf("Published server status for %s (ping successful: %v, acknowledged: %v)",
		m.serverId, pingStatus.Successful, ack)
}

func InitStatusMonitor(connManager *messaging.ConnectionManager, networkId, serverId, serverAddress string, childPid int, maxMemoryBytes int64, stopProcess func()) *StatusMonitor {
	monitor := NewStatusMonitor(connManager, networkId, serverId, serverAddress, childPid, maxMemoryBytes, stopProcess)
	go monitor.Start()
	return monitor
}
