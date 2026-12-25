package config

import (
	"flag"
	"fmt"
	"log"
	"os"
	"strconv"
	"strings"
	"time"
)

type Config struct {
	Command                    string
	NetworkId                  string
	NetworkSecret              string
	NatsUrl                    string
	NatsFailoverReconnectAfter time.Duration
	ServerHostId               string
	ServerId                   string
	ServerAddress              string
	MaxMemory                  string
	MaxMemoryBytes             int64
	LogsDir                    string
	ServerDir                  string // Directory where the server runs (for log file watching)
}

func Parse() *Config {
	cfg := &Config{}
	flag.StringVar(&cfg.Command, "command", "", "The command to execute")
	flag.StringVar(&cfg.NetworkId, "network-id", "", "Network ID")
	flag.StringVar(&cfg.NetworkSecret, "network-secret", "", "Network secret (default: $"+NetworkSecretVariable+"; prefer it, because every local user can read a process's arguments)")
	flag.StringVar(&cfg.NatsUrl, "nats-url", "nats://platform.simplecloud.app", "NATS URL")
	flag.DurationVar(&cfg.NatsFailoverReconnectAfter, "nats-failover-reconnect-after", 30*time.Second, "Force a full NATS reconnect if RECONNECTING lasts this long (0 disables forced failover reconnect)")
	flag.StringVar(&cfg.ServerHostId, "server-host-id", "", "Server Host ID")
	flag.StringVar(&cfg.ServerId, "server-id", "", "Server ID")
	flag.StringVar(&cfg.ServerAddress, "server-address", "", "Server Address")
	flag.StringVar(&cfg.MaxMemory, "max-memory", "", "Maximum memory limit (e.g., 1024M, 2G)")
	flag.StringVar(&cfg.LogsDir, "logs-dir", "logs", "Directory for internal wrapper logs")
	flag.StringVar(&cfg.ServerDir, "server-dir", "", "Server running directory for log file watching (defaults to current directory)")
	flag.Parse()
	cfg.NetworkSecret = networkSecretOrEnvironment(cfg.NetworkSecret)

	cfg.Validate()

	// Default server-dir to current working directory
	if cfg.ServerDir == "" {
		cwd, err := os.Getwd()
		if err != nil {
			log.Fatalf("Failed to get current working directory: %v", err)
		}
		cfg.ServerDir = cwd
	}

	if cfg.MaxMemory != "" {
		bytes, err := ParseMemoryString(cfg.MaxMemory)
		if err != nil {
			log.Fatalf("Invalid max-memory format: %v", err)
		}
		cfg.MaxMemoryBytes = bytes
	}

	return cfg
}

// NetworkSecretVariable holds the network secret when --network-secret is not given. The serverhost sets it instead
// of passing the flag, so the secret is not on the command line; serverhosts before that passed the flag.
const NetworkSecretVariable = "SIMPLECLOUD_NETWORK_SECRET"

func networkSecretOrEnvironment(flagValue string) string {
	if flagValue != "" {
		return flagValue
	}
	return os.Getenv(NetworkSecretVariable)
}

func (c *Config) Validate() {
	if c.Command == "" {
		log.Fatal("No command specified")
	}
	if c.NetworkId == "" {
		log.Fatal("No network ID specified")
	}
	if c.NetworkSecret == "" {
		log.Fatal("No network secret specified")
	}
	if c.NatsUrl == "" {
		log.Fatal("No controller URL specified")
	}
	if c.ServerHostId == "" {
		log.Fatal("No server host ID specified")
	}
	if c.ServerAddress == "" {
		log.Fatal("No server address specified")
	}
	if c.NatsFailoverReconnectAfter < 0 {
		log.Fatal("nats-failover-reconnect-after must be >= 0")
	}
}

func ParseMemoryString(memStr string) (int64, error) {
	memStr = strings.TrimSpace(memStr)
	if memStr == "" {
		return 0, fmt.Errorf("empty memory string")
	}

	memStr = strings.ToUpper(memStr)
	var multiplier int64 = 1024 * 1024

	if strings.HasSuffix(memStr, "K") {
		multiplier = 1024
		memStr = strings.TrimSuffix(memStr, "K")
	} else if strings.HasSuffix(memStr, "M") {
		multiplier = 1024 * 1024
		memStr = strings.TrimSuffix(memStr, "M")
	} else if strings.HasSuffix(memStr, "G") {
		multiplier = 1024 * 1024 * 1024
		memStr = strings.TrimSuffix(memStr, "G")
	} else if strings.HasSuffix(memStr, "T") {
		multiplier = 1024 * 1024 * 1024 * 1024
		memStr = strings.TrimSuffix(memStr, "T")
	}

	value, err := strconv.ParseInt(memStr, 10, 64)
	if err != nil {
		return 0, fmt.Errorf("invalid number: %w", err)
	}

	return value * multiplier, nil
}

// ShutdownConfig contains all timeout values for graceful shutdown.
// Centralizing these prevents mismatches between components.
type ShutdownConfig struct {
	// TotalGracePeriod is the maximum time allowed for graceful shutdown
	// before force-killing the process group.
	TotalGracePeriod time.Duration

	// ConsoleCommandWait is time to wait after sending stop/end commands
	// before escalating to signals.
	ConsoleCommandWait time.Duration

	// SignalEscalationInterval is time between signal escalations
	// (SIGINT -> SIGTERM -> SIGKILL).
	SignalEscalationInterval time.Duration
}

// DefaultShutdownConfig returns sensible defaults for Minecraft servers.
// Total grace period: 45 seconds
// - Console commands: 15 seconds
// - SIGINT: 15 seconds
// - SIGTERM: 15 seconds
// - Then SIGKILL
func DefaultShutdownConfig() ShutdownConfig {
	return ShutdownConfig{
		TotalGracePeriod:         45 * time.Second,
		ConsoleCommandWait:       15 * time.Second,
		SignalEscalationInterval: 15 * time.Second,
	}
}
