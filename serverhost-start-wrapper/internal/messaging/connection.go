package messaging

import (
	"sync"
	"sync/atomic"
	"time"

	"github.com/nats-io/nats.go"
)

type ConnectionManager struct {
	mu                 sync.RWMutex
	conn               *nats.Conn
	natsUrl            string
	networkId          string
	networkSecret      string
	failoverTimeout    time.Duration
	setupSubscriptions func(*nats.Conn) []*nats.Subscription
	monitorStopCh      chan struct{}
	monitorStoppedCh   chan struct{}
}

var reconnectCount atomic.Int64

func NewConnectionManager(
	natsUrl,
	networkId,
	networkSecret string,
	failoverTimeout time.Duration,
	setupSubscriptions func(*nats.Conn) []*nats.Subscription,
) (*ConnectionManager, error) {
	conn, err := createNatsConnection(natsUrl, networkId, networkSecret, setupSubscriptions)
	if err != nil {
		return nil, err
	}

	cm := &ConnectionManager{
		conn:               conn,
		natsUrl:            natsUrl,
		networkId:          networkId,
		networkSecret:      networkSecret,
		failoverTimeout:    failoverTimeout,
		setupSubscriptions: setupSubscriptions,
		monitorStopCh:      make(chan struct{}),
		monitorStoppedCh:   make(chan struct{}),
	}

	cm.startMonitoring()
	return cm, nil
}

func (cm *ConnectionManager) GetConnection() *nats.Conn {
	cm.mu.RLock()
	defer cm.mu.RUnlock()
	return cm.conn
}

func (cm *ConnectionManager) startMonitoring() {
	go func() {
		ticker := time.NewTicker(2 * time.Second)
		defer ticker.Stop()
		defer close(cm.monitorStoppedCh)
		var reconnectingSince time.Time

		for {
			select {
			case <-ticker.C:
				cm.mu.RLock()
				conn := cm.conn
				cm.mu.RUnlock()

				if conn == nil || Shutdown.IsShuttingDown() {
					reconnectingSince = time.Time{}
					continue
				}

				status := conn.Status()

				if status == nats.CLOSED {
					reconnectingSince = time.Time{}
					StderrPrintf("[%s] NATS connection is CLOSED, attempting to reconnect...", time.Now().Format(time.RFC3339))
					cm.reconnect()
					continue
				}

				if status == nats.RECONNECTING {
					if reconnectingSince.IsZero() {
						reconnectingSince = time.Now()
					}

					if cm.failoverTimeout > 0 && time.Since(reconnectingSince) >= cm.failoverTimeout {
						StderrPrintf("[%s] NATS has been reconnecting for %v, forcing a full reconnect to refresh DNS resolution...", time.Now().Format(time.RFC3339), time.Since(reconnectingSince).Round(time.Second))
						reconnectingSince = time.Time{}
						cm.reconnect()
					}
					continue
				}

				reconnectingSince = time.Time{}
			case <-cm.monitorStopCh:
				return
			}
		}
	}()
}

func (cm *ConnectionManager) reconnect() {
	cm.mu.Lock()
	defer cm.mu.Unlock()

	if cm.conn != nil {
		cm.conn.Close()
	}

	backoff := 1 * time.Second
	maxBackoff := 30 * time.Second

	for {
		if Shutdown.IsShuttingDown() {
			return
		}

		newConn, err := createNatsConnection(cm.natsUrl, cm.networkId, cm.networkSecret, cm.setupSubscriptions)
		if err != nil {
			StderrPrintf("[%s] Failed to reconnect to NATS: %v, retrying in %v...", time.Now().Format(time.RFC3339), err, backoff)
			cm.mu.Unlock()
			time.Sleep(backoff)
			cm.mu.Lock()

			backoff *= 2
			if backoff > maxBackoff {
				backoff = maxBackoff
			}
			continue
		}

		cm.conn = newConn

		if cm.setupSubscriptions != nil {
			Subscriptions.Cleanup()
			newSubs := cm.setupSubscriptions(newConn)
			Subscriptions.Add(newSubs)
			StderrPrintf("[%s] Successfully reconnected to NATS and recreated %d subscriptions", time.Now().Format(time.RFC3339), len(newSubs))
		}

		return
	}
}

func (cm *ConnectionManager) Stop() {
	close(cm.monitorStopCh)
	<-cm.monitorStoppedCh

	cm.mu.Lock()
	defer cm.mu.Unlock()

	if cm.conn != nil {
		cm.conn.Drain()
		cm.conn.Close()
	}
}

func IsConnectionHealthy(nc *nats.Conn) bool {
	if nc == nil {
		return false
	}
	status := nc.Status()
	return status == nats.CONNECTED || status == nats.RECONNECTING
}

func createNatsConnection(natsUrl string, networkId string, networkSecret string, setupSubscriptions func(*nats.Conn) []*nats.Subscription) (*nats.Conn, error) {
	natsConnection, err := nats.Connect(natsUrl,
		nats.UserInfo(networkId, networkSecret),
		nats.CustomInboxPrefix(networkId+"._INBOX"),
		nats.MaxReconnects(-1),
		nats.ReconnectWait(1*time.Second),
		nats.ReconnectJitter(500*time.Millisecond, 2*time.Second),
		nats.PingInterval(20*time.Second),
		nats.MaxPingsOutstanding(3),
		nats.Timeout(10*time.Second),
		nats.DrainTimeout(10*time.Second),
		nats.RetryOnFailedConnect(true),
		nats.ErrorHandler(func(nc *nats.Conn, sub *nats.Subscription, err error) {
			if err != nil && !Shutdown.IsShuttingDown() {
				StderrPrintf("[%s] NATS error: %v", time.Now().Format(time.RFC3339), err)
			}
		}),
		nats.DisconnectErrHandler(func(nc *nats.Conn, err error) {
			if err != nil && !Shutdown.IsShuttingDown() {
				StderrPrintf("[%s] NATS connection lost: %v", time.Now().Format(time.RFC3339), err)
			}
		}),
		nats.ReconnectHandler(func(nc *nats.Conn) {
			count := reconnectCount.Add(1)
			StderrPrintf("[%s] NATS connection reestablished (reconnect #%d)", time.Now().Format(time.RFC3339), count)

			Subscriptions.Cleanup()

			if setupSubscriptions != nil {
				newSubs := setupSubscriptions(nc)
				Subscriptions.Add(newSubs)
				StderrPrintf("[%s] Recreated %d subscriptions after reconnect", time.Now().Format(time.RFC3339), len(newSubs))
			}
		}),
		nats.ClosedHandler(func(nc *nats.Conn) {
			if !Shutdown.IsShuttingDown() {
				StderrPrintf("[%s] NATS connection permanently closed", time.Now().Format(time.RFC3339))
			}
			Subscriptions.Cleanup()
		}),
	)
	if err != nil {
		return nil, err
	}

	return natsConnection, nil
}
