package messaging

import "testing"

func TestDetermineTraceId_KeepsCauseChainInSingleTrace(t *testing.T) {
	publisher := &LogPublisher{
		serverId: "server-1",
	}

	root := publisher.determineTraceId("java.lang.RuntimeException: boom")
	if root == "" {
		t.Fatal("expected root exception to start a trace id")
	}

	stackLine := publisher.determineTraceId("\tat com.example.Main.main(Main.java:42)")
	if stackLine != root {
		t.Fatalf("expected stack line to keep same trace id, got %q want %q", stackLine, root)
	}

	causedBy := publisher.determineTraceId("Caused by: java.io.IOException: disk error")
	if causedBy != root {
		t.Fatalf("expected caused-by line to keep same trace id, got %q want %q", causedBy, root)
	}

	suppressed := publisher.determineTraceId("Suppressed: java.lang.IllegalStateException: suppressed")
	if suppressed != root {
		t.Fatalf("expected suppressed line to keep same trace id, got %q want %q", suppressed, root)
	}

	commonFrames := publisher.determineTraceId("\t... 12 common frames omitted")
	if commonFrames != root {
		t.Fatalf("expected common-frames line to keep same trace id, got %q want %q", commonFrames, root)
	}

	end := publisher.determineTraceId("[12:00:01 INFO] Server thread started")
	if end != "" {
		t.Fatalf("expected non-stack line to end trace, got %q", end)
	}
}

func TestDetermineTraceId_StandaloneCausedByStartsTrace(t *testing.T) {
	publisher := &LogPublisher{
		serverId: "server-1",
	}

	traceId := publisher.determineTraceId("Caused by: java.net.SocketException: reset")
	if traceId == "" {
		t.Fatal("expected standalone caused-by line to start trace id")
	}
}
