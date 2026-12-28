package monitor

import (
	"bytes"
	"io"
	"net"
	"os"
	"testing"
	"time"

	controllerv2 "buf.build/gen/go/simplecloud/controller/protocolbuffers/go/simplecloud/controller/v2"
	"github.com/golang/protobuf/proto"
	"github.com/nats-io/nats.go"

	"serverhost-start-wrapper/internal/messaging"
)

type receivedReport struct {
	at         time.Time
	successful bool
}

// Run with NATS_TEST_URL pointing to an isolated broker without authentication.
func TestServerIsReportedRightAfterItIsReady(t *testing.T) {
	url := os.Getenv("NATS_TEST_URL")
	if url == "" {
		t.Skip("set NATS_TEST_URL to run the NATS integration test")
	}

	servers := []struct {
		name string
		// The time between listening, which leaves pings unanswered, and answering them.
		loadTime   time.Duration
		answerTime time.Duration
		// Like docker-proxy while the server in the container doesn't listen yet.
		closesUntilReady bool
		// Like BungeeCord with connection_throttle_limit 1.
		answersOneConnection bool
	}{
		{name: "fast server"},
		{name: "server that answers slowly", answerTime: 400 * time.Millisecond},
		{name: "server that listens before it is ready", loadTime: 3 * time.Second, answerTime: 400 * time.Millisecond},
		{name: "server that throttles connections", answersOneConnection: true},
		{name: "server in Docker that throttles connections", loadTime: time.Second, closesUntilReady: true, answersOneConnection: true},
	}
	for _, server := range servers {
		t.Run(server.name, func(t *testing.T) {
			reports := subscribeAsController(t, url)
			address := reserveAddress(t)
			startMonitor(t, url, address)

			beforeStart := awaitReport(t, reports)
			if beforeStart.successful {
				t.Fatal("expected a failed ping before the server listens")
			}

			time.Sleep(500 * time.Millisecond)
			readyAt := time.Now().Add(server.loadTime)
			serveStatus(t, address, readyAt, server.answerTime, server.closesUntilReady, server.answersOneConnection)

			first := awaitReport(t, reports)
			if !first.successful {
				t.Fatal("expected no further failed report before the server is ready")
			}
			if delay := first.at.Sub(readyAt); delay > time.Second {
				t.Fatalf("the server was reported %v after it was ready", delay)
			}

			second := awaitReport(t, reports)
			if delay := second.at.Sub(first.at); delay > 2*time.Second {
				t.Fatalf("the second report followed %v after the first", delay)
			}
		})
	}
}

func startMonitor(t *testing.T, url, address string) {
	t.Helper()
	manager, err := messaging.NewConnectionManager(url, "network1", "secret", time.Minute, nil)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(manager.Stop)
	messaging.InitLogger(manager, "network1", "server1")

	monitor := NewStatusMonitor(manager, "network1", "server1", address, os.Getpid(), 0, nil)
	stopped := make(chan struct{})
	go func() {
		monitor.Start()
		close(stopped)
	}()
	t.Cleanup(func() {
		monitor.Stop()
		<-stopped
	})
}

func subscribeAsController(t *testing.T, url string) <-chan receivedReport {
	t.Helper()
	controller, err := nats.Connect(url)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(controller.Close)

	accepted, err := proto.Marshal(&controllerv2.StatusAcknowledgment{Accepted: true})
	if err != nil {
		t.Fatal(err)
	}
	reports := make(chan receivedReport, 10)
	_, err = controller.Subscribe("network1.server.server1.status", func(message *nats.Msg) {
		event := &controllerv2.ServerStatusEvent{}
		if err := proto.Unmarshal(message.Data, event); err != nil {
			t.Error(err)
		}
		reports <- receivedReport{at: time.Now(), successful: event.Ping.GetSuccessful()}
		if err := message.Respond(accepted); err != nil {
			t.Error(err)
		}
	})
	if err != nil {
		t.Fatal(err)
	}
	if err := controller.FlushTimeout(time.Second); err != nil {
		t.Fatal(err)
	}
	return reports
}

func awaitReport(t *testing.T, reports <-chan receivedReport) receivedReport {
	t.Helper()
	select {
	case report := <-reports:
		return report
	case <-time.After(10 * time.Second):
		t.Fatal("no status report arrived")
		return receivedReport{}
	}
}

// reserveAddress returns a local address that nothing listens on.
func reserveAddress(t *testing.T) string {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	return listener.Addr().String()
}

// serveStatus listens on address and, from readyAt on, answers plain Java status pings, each after answerTime. Like
// Paper and vanilla, it never answers a ping that starts with a PROXY header. With closesUntilReady it closes
// connections before readyAt instead of leaving them unanswered. With answersOneConnection it closes every connection
// after the first of the others.
func serveStatus(t *testing.T, address string, readyAt time.Time, answerTime time.Duration, closesUntilReady, answersOneConnection bool) {
	t.Helper()
	listener, err := net.Listen("tcp", address)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { listener.Close() })

	go func() {
		kept := 0
		for {
			connection, err := listener.Accept()
			if err != nil {
				return
			}
			tooEarly := closesUntilReady && time.Now().Before(readyAt)
			throttled := answersOneConnection && kept > 0
			if tooEarly || throttled {
				connection.Close()
				continue
			}
			kept++
			go answerStatusPing(connection, readyAt, answerTime)
		}
	}()
}

func answerStatusPing(connection net.Conn, readyAt time.Time, answerTime time.Duration) {
	defer connection.Close()
	time.Sleep(time.Until(readyAt))

	request := make([]byte, 1024)
	length, err := connection.Read(request)
	if err != nil {
		return
	}
	if bytes.HasPrefix(request[:length], []byte("PROXY")) {
		io.Copy(io.Discard, connection)
		return
	}

	time.Sleep(answerTime)
	status := `{"players":{"max":20,"online":0}}`
	packet := append([]byte{0x00, byte(len(status))}, status...)
	connection.Write(append([]byte{byte(len(packet))}, packet...))
}
