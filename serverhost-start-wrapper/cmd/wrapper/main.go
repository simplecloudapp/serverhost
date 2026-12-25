package main

import (
	"context"
	"fmt"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/nats-io/nats.go"

	"serverhost-start-wrapper/internal/config"
	"serverhost-start-wrapper/internal/messaging"
	"serverhost-start-wrapper/internal/monitor"
	"serverhost-start-wrapper/internal/process"
)

func main() {
	cfg := config.Parse()

	if err := messaging.InitFileLogger(cfg.LogsDir); err != nil {
		messaging.StderrPrintf("Failed to initialize file logger: %v", err)
	}
	defer func() {
		if messaging.InternalLogger != nil {
			messaging.InternalLogger.Close()
		}
	}()

	messaging.InternalLogger.Info("Starting wrapper for server %s", cfg.ServerId)
	messaging.InternalLogger.Info("Config: NetworkId=%s, NatsUrl=%s, ServerAddress=%s", cfg.NetworkId, cfg.NatsUrl, cfg.ServerAddress)

	connManager, err := setupNatsConnection(cfg)
	if err != nil {
		messaging.StderrPrintf("Failed to create NATS connection: %v", err)
		messaging.InternalLogger.Error("Failed to create NATS connection: %v", err)
		return
	}
	defer cleanupNatsConnection(connManager)

	messaging.InternalLogger.Info("NATS connection established")

	messaging.InitLogger(connManager, cfg.NetworkId, cfg.ServerId)
	messaging.InitLogPublisher(connManager, cfg.NetworkId, cfg.ServerId)

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	var statusMonitor *monitor.StatusMonitor
	hooks := createHooks(connManager, cfg, &statusMonitor)

	setupSignalHandler(cancel)

	if err := process.RunWithHooks(cfg.Command, hooks, ctx); err != nil {
		if err != context.Canceled {
			messaging.Logger.Printf("Process error: %v", err)
		}
	}
}

func setupNatsConnection(cfg *config.Config) (*messaging.ConnectionManager, error) {
	setupFunc := func(nc *nats.Conn) []*nats.Subscription {
		return setupSubscriptions(nc, cfg)
	}

	cm, err := messaging.NewConnectionManager(
		cfg.NatsUrl,
		cfg.NetworkId,
		cfg.NetworkSecret,
		cfg.NatsFailoverReconnectAfter,
		setupFunc,
	)
	if err != nil {
		return nil, err
	}

	initialSubs := setupSubscriptions(cm.GetConnection(), cfg)
	messaging.Subscriptions.Add(initialSubs)

	return cm, nil
}

func setupSubscriptions(nc *nats.Conn, cfg *config.Config) []*nats.Subscription {
	var subs []*nats.Subscription

	sub1, err := nc.Subscribe(
		fmt.Sprintf("%s.server.%s.stop", cfg.NetworkId, cfg.ServerId),
		handleStopRequest(nc, cfg.ServerId),
	)
	if err != nil {
		messaging.StderrPrintf("Failed to subscribe to stop channel: %v", err)
	} else {
		subs = append(subs, sub1)
	}

	sub2, err := nc.Subscribe(
		fmt.Sprintf("%s.server.%s.command", cfg.NetworkId, cfg.ServerId),
		handleCommandRequest(),
	)
	if err != nil {
		messaging.StderrPrintf("Failed to subscribe to command channel: %v", err)
	} else {
		subs = append(subs, sub2)
	}

	sub3, err := nc.Subscribe(
		fmt.Sprintf("%s.server.%s.ping", cfg.NetworkId, cfg.ServerId),
		handlePingRequest(nc),
	)
	if err != nil {
		messaging.StderrPrintf("Failed to subscribe to ping channel: %v", err)
	} else {
		subs = append(subs, sub3)
	}

	return subs
}

func handleStopRequest(nc *nats.Conn, serverId string) func(*nats.Msg) {
	return func(msg *nats.Msg) {
		messaging.InternalLogger.Info("=== STOP REQUEST RECEIVED ===")
		messaging.InternalLogger.Info("Server ID: %s", serverId)
		messaging.InternalLogger.Info("Reply subject: %s", msg.Reply)
		messaging.InternalLogger.Info("Message data length: %d bytes", len(msg.Data))

		messaging.Logger.Printf("Received stop request for server %s", serverId)
		messaging.StderrPrintf("[Start-Wrapper] Received stop request for server %s", serverId)

		messaging.InternalLogger.Info("Sending stop acknowledgment...")
		messaging.SendStopAcknowledgment(nc, serverId, msg.Reply)
		messaging.InternalLogger.Info("Stop acknowledgment sent")

		messaging.InternalLogger.Info("Initiating child process stop...")
		process.StopChildProcess()
		messaging.InternalLogger.Info("Child process shutdown requested")
	}
}

func handleCommandRequest() func(*nats.Msg) {
	return func(msg *nats.Msg) {
		command := string(msg.Data)
		pty := process.GetCurrentPty()
		if pty != nil {
			if _, err := pty.Write([]byte(command + "\n")); err != nil {
				messaging.Logger.Printf("Failed to write command to PTY: %v", err)
			}
		}
	}
}

func handlePingRequest(nc *nats.Conn) func(*nats.Msg) {
	return func(msg *nats.Msg) {
		if msg.Reply != "" {
			if err := nc.Publish(msg.Reply, []byte{0x01}); err != nil {
				messaging.Logger.Printf("Failed to respond to ping: %v", err)
			}
		}
	}
}

func cleanupNatsConnection(cm *messaging.ConnectionManager) {
	messaging.Shutdown.MarkShuttingDown()
	cm.Stop()
}

func createHooks(cm *messaging.ConnectionManager, cfg *config.Config, statusMonitor **monitor.StatusMonitor) process.Hooks {
	return process.Hooks{
		OnOutput: func(line string) {
			if messaging.LogPublisherInstance != nil {
				messaging.LogPublisherInstance.Publish(line)
			}
		},
		OnStart: func(pid int) {
			*statusMonitor = monitor.InitStatusMonitor(cm, cfg.NetworkId, cfg.ServerId, cfg.ServerAddress, pid, cfg.MaxMemoryBytes, process.StopChildProcess)
			messaging.Logger.Printf("Started server status monitor for server %s", cfg.ServerId)
		},
		OnStop: func(exitCode int) {
			messaging.InternalLogger.Info("=== SERVER PROCESS STOPPED ===")
			messaging.InternalLogger.Info("Exit code: %d", exitCode)

			messaging.StderrPrintf("[Start-Wrapper] Server process exited with code %d", exitCode)
			messaging.InternalLogger.Info("Marking shutdown state...")
			messaging.Shutdown.MarkShuttingDown()
			messaging.Logger.Printf("Server stopped with exit code %d", exitCode)

			if *statusMonitor != nil {
				messaging.InternalLogger.Info("Stopping status monitor...")
				(*statusMonitor).Stop()
				messaging.Logger.Printf("Stopped server status monitor for server %s", cfg.ServerId)
				messaging.InternalLogger.Info("Status monitor stopped")
			} else {
				messaging.InternalLogger.Warn("Status monitor was nil, skipping stop")
			}

			crashed := exitCode != 0
			reason := process.DetermineStopReason(crashed)
			messaging.InternalLogger.Info("Stop reason determined: crashed=%v, reason=%s", crashed, reason)

			messaging.InternalLogger.Info("Publishing stopped event to NATS...")
			messaging.PublishStoppedEvent(cm.GetConnection(), cfg.NetworkId, cfg.ServerId, exitCode, crashed, reason)
			messaging.InternalLogger.Info("Stopped event published")
			messaging.InternalLogger.Info("=== STOP SEQUENCE COMPLETE ===")
		},
	}
}

func setupSignalHandler(cancel context.CancelFunc) {
	sigChan := make(chan os.Signal, 1)
	signal.Notify(sigChan, syscall.SIGINT, syscall.SIGTERM)

	go func() {
		sig := <-sigChan

		messaging.InternalLogger.Info("=== SIGNAL RECEIVED ===")
		messaging.InternalLogger.Info("Signal: %v", sig)

		messaging.Logger.Printf("Received signal: %v, initiating graceful shutdown", sig)
		messaging.StderrPrintf("[Start-Wrapper] Received signal: %v, stopping child process", sig)

		messaging.InternalLogger.Info("Marking shutdown state...")
		messaging.Shutdown.MarkShuttingDown()

		messaging.InternalLogger.Info("Sending stop signal to child process...")
		process.StopChildProcess()

		// Use centralized shutdown configuration for consistent timeouts
		shutdownCfg := config.DefaultShutdownConfig()
		shutdownWaitTimeout := shutdownCfg.TotalGracePeriod + 5*time.Second
		shutdownDeadline := time.Now().Add(shutdownWaitTimeout)
		messaging.InternalLogger.Info("Waiting for child process shutdown (timeout: %v)...", shutdownWaitTimeout)

		for time.Now().Before(shutdownDeadline) {
			if !process.IsChildProcessRunning() {
				messaging.InternalLogger.Info("Child process exited gracefully")
				messaging.Logger.Printf("Child process exited gracefully")
				cancel()
				return
			}
			time.Sleep(100 * time.Millisecond)
		}

		if process.IsChildProcessRunning() {
			messaging.InternalLogger.Warn("Child process did not exit within %v, force killing process group", shutdownWaitTimeout)
			messaging.Logger.Printf("Child process did not exit within %v, force killing process group", shutdownWaitTimeout)
			messaging.StderrPrintf("[Start-Wrapper] Child process did not exit gracefully, force killing process group")
			process.ForceKillChildProcess()
			messaging.InternalLogger.Info("SIGKILL sent to process group")
		}

		cancel()
	}()
}
