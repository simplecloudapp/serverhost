package messaging

import (
	"os"
	"strings"
	"testing"
	"time"

	"github.com/nats-io/nats.go"
)

// Run with NATS_TEST_URL pointing to an isolated broker without authentication.
func TestNetworkInboxRequestsSurviveFullReconnect(t *testing.T) {
	url := os.Getenv("NATS_TEST_URL")
	if url == "" {
		t.Skip("set NATS_TEST_URL to run the NATS integration test")
	}

	legacyPeer, err := nats.Connect(url)
	if err != nil {
		t.Fatal(err)
	}
	defer legacyPeer.Close()

	manager, err := NewConnectionManager(url, "network1", "secret", time.Minute, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer manager.Stop()

	subject := "network1.test." + nats.NewInbox()
	replySubjects := make(chan string, 2)
	_, err = legacyPeer.Subscribe(subject, func(message *nats.Msg) {
		replySubjects <- message.Reply
		if err := message.Respond(message.Data); err != nil {
			t.Error(err)
		}
	})
	if err != nil {
		t.Fatal(err)
	}
	if err := legacyPeer.FlushTimeout(time.Second); err != nil {
		t.Fatal(err)
	}

	for attempt := 0; attempt < 2; attempt++ {
		if attempt > 0 {
			manager.reconnect()
		}
		response, err := manager.GetConnection().Request(subject, []byte("status"), 5*time.Second)
		if err != nil {
			t.Fatal(err)
		}
		if string(response.Data) != "status" {
			t.Fatalf("unexpected response: %q", response.Data)
		}
		select {
		case reply := <-replySubjects:
			if !strings.HasPrefix(reply, "network1._INBOX.") {
				t.Fatalf("request used an unscoped reply subject: %q", reply)
			}
		case <-time.After(time.Second):
			t.Fatal("legacy peer did not observe the request reply subject")
		}
	}
}
