package messaging

import (
	"fmt"
	"time"

	controllerv2 "buf.build/gen/go/simplecloud/controller/protocolbuffers/go/simplecloud/controller/v2"
	"github.com/golang/protobuf/proto"
	"github.com/nats-io/nats.go"
)

func PublishStoppedEvent(nc *nats.Conn, networkId, serverId string, exitCode int, crashed bool, reason string) {
	InternalLogger.Info("PublishStoppedEvent: Preparing event for server %s", serverId)
	InternalLogger.Info("PublishStoppedEvent: exitCode=%d, crashed=%v, reason=%s", exitCode, crashed, reason)

	stoppedEvent := &controllerv2.InternalServerStoppedEvent{
		ServerId:  serverId,
		ExitCode:  int32(exitCode),
		Crashed:   crashed,
		Reason:    reason,
		Timestamp: time.Now().Unix(),
	}

	eventBytes, err := proto.Marshal(stoppedEvent)
	if err != nil {
		InternalLogger.Error("PublishStoppedEvent: Failed to marshal: %v", err)
		Logger.Printf("Failed to marshal stopped event: %v", err)
		return
	}

	subject := fmt.Sprintf("%s.server.%s.stopped", networkId, serverId)
	InternalLogger.Info("PublishStoppedEvent: Publishing to subject %s", subject)
	PublishWithRetry(nc, subject, eventBytes, 5)
}

func PublishWithRetry(nc *nats.Conn, subject string, data []byte, maxRetries int) {
	InternalLogger.Info("PublishWithRetry: Starting publish to %s (maxRetries=%d)", subject, maxRetries)
	retryDelay := 1 * time.Second
	for i := 0; i < maxRetries; i++ {
		if !IsConnectionHealthy(nc) {
			if i < maxRetries-1 {
				InternalLogger.Warn("PublishWithRetry: Connection not healthy (attempt %d/%d), retrying in %v", i+1, maxRetries, retryDelay)
				Logger.Printf("Connection not healthy (status: %v), retrying in %v...", nc.Status(), retryDelay)
				time.Sleep(retryDelay)
				retryDelay *= 2
				continue
			} else {
				InternalLogger.Error("PublishWithRetry: Failed after %d retries - connection unhealthy", maxRetries)
				Logger.Printf("Failed to publish after %d retries - connection unhealthy (status: %v)", maxRetries, nc.Status())
				break
			}
		}

		err := nc.Publish(subject, data)
		if err == nil {
			InternalLogger.Info("PublishWithRetry: Successfully published to %s", subject)
			Logger.Printf("Successfully published message to %s", subject)
			break
		}

		if i < maxRetries-1 {
			InternalLogger.Warn("PublishWithRetry: Attempt %d/%d failed: %v", i+1, maxRetries, err)
			Logger.Printf("Failed to publish (attempt %d/%d): %v, retrying...", i+1, maxRetries, err)
			time.Sleep(retryDelay)
			retryDelay *= 2
		} else {
			InternalLogger.Error("PublishWithRetry: Failed after %d retries: %v", maxRetries, err)
			Logger.Printf("Failed to publish after %d retries: %v", maxRetries, err)
		}
	}
}

func SendStopAcknowledgment(nc *nats.Conn, serverId string, replySubject string) {
	InternalLogger.Info("SendStopAcknowledgment: Preparing ack for server %s", serverId)
	InternalLogger.Info("SendStopAcknowledgment: Reply subject: %s", replySubject)

	ack := &controllerv2.StopServerAcknowledgment{
		ServerId:  serverId,
		Accepted:  true,
		Timestamp: time.Now().Unix(),
	}

	ackBytes, err := proto.Marshal(ack)
	if err != nil {
		InternalLogger.Error("SendStopAcknowledgment: Failed to marshal: %v", err)
		Logger.Printf("Failed to marshal stop acknowledgment: %v", err)
		return
	}

	if replySubject != "" {
		if err := nc.Publish(replySubject, ackBytes); err != nil {
			InternalLogger.Error("SendStopAcknowledgment: Failed to publish: %v", err)
			Logger.Printf("Failed to send stop acknowledgment: %v", err)
		} else {
			InternalLogger.Info("SendStopAcknowledgment: Successfully sent for server %s", serverId)
			Logger.Printf("Sent stop acknowledgment for server %s", serverId)
		}
	} else {
		InternalLogger.Warn("SendStopAcknowledgment: No reply subject provided, skipping")
	}
}
