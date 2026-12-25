package messaging

import (
	"fmt"
	"io"
	"log"
	"os"
)

type carriageReturnWriter struct {
	w io.Writer
}

func (c *carriageReturnWriter) Write(p []byte) (n int, err error) {
	if _, err := c.w.Write([]byte("\r\033[K")); err != nil {
		return 0, err
	}
	return c.w.Write(p)
}

type NatsLogger struct {
	connManager *ConnectionManager
	networkId   string
	serverId    string
	stdLogger   *log.Logger
}

func NewNatsLogger(connManager *ConnectionManager, networkId, serverId string) *NatsLogger {
	return &NatsLogger{
		connManager: connManager,
		networkId:   networkId,
		serverId:    serverId,
		stdLogger:   log.New(&carriageReturnWriter{os.Stderr}, "", log.LstdFlags),
	}
}

func (l *NatsLogger) Printf(format string, v ...interface{}) {
	message := fmt.Sprintf(format, v...)
	subject := fmt.Sprintf("%s.server.%s.wrapper.logs", l.networkId, l.serverId)

	natsConn := l.connManager.GetConnection()
	if !IsConnectionHealthy(natsConn) {
		l.stdLogger.Println(message)
		return
	}

	if err := natsConn.Publish(subject, []byte(message)); err != nil {
		if !Shutdown.IsShuttingDown() {
			l.stdLogger.Printf("Failed to publish log to NATS (status: %v): %v", natsConn.Status(), err)
		}
		l.stdLogger.Println(message)
	}
}

func (l *NatsLogger) Println(v ...interface{}) {
	message := fmt.Sprintln(v...)
	subject := fmt.Sprintf("%s.server.%s.wrapper.logs", l.networkId, l.serverId)

	natsConn := l.connManager.GetConnection()
	if !IsConnectionHealthy(natsConn) {
		l.stdLogger.Println(message)
		return
	}

	if err := natsConn.Publish(subject, []byte(message)); err != nil {
		if !Shutdown.IsShuttingDown() {
			l.stdLogger.Printf("Failed to publish log to NATS (status: %v): %v", natsConn.Status(), err)
		}
		l.stdLogger.Println(message)
	}
}

func (l *NatsLogger) Fatal(v ...interface{}) {
	l.Println(v...)
	os.Exit(1)
}

func (l *NatsLogger) Fatalf(format string, v ...interface{}) {
	l.Printf(format, v...)
	os.Exit(1)
}

var Logger *NatsLogger

func InitLogger(connManager *ConnectionManager, networkId, serverId string) {
	Logger = NewNatsLogger(connManager, networkId, serverId)
}

func StderrPrintf(format string, v ...interface{}) {
	fmt.Fprintf(os.Stderr, "\r\033[K"+format+"\n", v...)
}
