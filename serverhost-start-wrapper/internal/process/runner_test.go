package process

import (
	"bytes"
	"io"
	"strings"
	"testing"
	"time"

	"github.com/charmbracelet/x/ansi"
)

func TestCopyOutputHandlesLargeSingleLine(t *testing.T) {
	largeLine := strings.Repeat("x", 200*1024)
	input := largeLine + "\nnext line\n"

	var stdout bytes.Buffer
	var lines []string

	err := copyOutput(strings.NewReader(input), &stdout, func(line string) {
		lines = append(lines, line)
	})
	if err != io.EOF {
		t.Fatalf("expected EOF, got %v", err)
	}

	if stdout.String() != input {
		t.Fatalf("stdout did not receive the full output")
	}

	if len(lines) != 2 {
		t.Fatalf("expected 2 output lines, got %d", len(lines))
	}

	if lines[0] != largeLine {
		t.Fatalf("first line length mismatch: got %d want %d", len(lines[0]), len(largeLine))
	}

	if lines[1] != "next line" {
		t.Fatalf("unexpected second line: %q", lines[1])
	}
}

func TestProcessOutputChunkPreservesSplitLinesAcrossChunks(t *testing.T) {
	var lines []string
	collector := newTerminalOutputCollector(func(line string) {
		lines = append(lines, line)
	})
	collector.inAutocompleteWindow = func() bool { return false }

	collector.Write([]byte("first part "))
	collector.Write([]byte("second part\nthird\n"))

	if len(lines) != 2 {
		t.Fatalf("expected 2 lines, got %d", len(lines))
	}

	if lines[0] != "first part second part" {
		t.Fatalf("unexpected first line: %q", lines[0])
	}

	if lines[1] != "third" {
		t.Fatalf("unexpected second line: %q", lines[1])
	}
}

func TestTerminalOutputCollectorHandlesCarriageReturnEraseLine(t *testing.T) {
	var lines []string
	collector := newTerminalOutputCollector(func(line string) {
		lines = append(lines, line)
	})
	collector.inAutocompleteWindow = func() bool { return false }

	collector.Write([]byte("\x1b[32m> sto"))
	collector.Write([]byte("\r\x1b[K\x1b[33m[12:00:00] [Server thread/INFO]: Started\x1b[0m\n"))

	if len(lines) != 1 {
		t.Fatalf("expected 1 line, got %d", len(lines))
	}

	if lines[0] != "\x1b[33m[12:00:00] [Server thread/INFO]: Started"+ansi.ResetStyle {
		t.Fatalf("unexpected line: %q", lines[0])
	}
}

func TestTerminalOutputCollectorSuppressesAutocompleteOutput(t *testing.T) {
	var lines []string
	collector := newTerminalOutputCollector(func(line string) {
		lines = append(lines, line)
	})
	collector.inAutocompleteWindow = func() bool { return true }

	collector.Write([]byte("help    list    stop    whitelist\n"))
	collector.Write([]byte("\x1b[32m[12:00:00] [Server thread/INFO]: Done\x1b[0m\n"))

	if len(lines) != 1 {
		t.Fatalf("expected 1 line, got %d: %#v", len(lines), lines)
	}

	if lines[0] != "\x1b[32m[12:00:00] [Server thread/INFO]: Done"+ansi.ResetStyle {
		t.Fatalf("unexpected line: %q", lines[0])
	}
}

func TestTerminalOutputCollectorSuppressesPaperCompletionWithoutTabSignal(t *testing.T) {
	var lines []string
	now := time.Date(2026, 7, 5, 22, 7, 33, 0, time.UTC)
	collector := newTerminalOutputCollector(func(line string) {
		lines = append(lines, line)
	})
	collector.inAutocompleteWindow = func() bool { return false }
	collector.now = func() time.Time { return now }

	collector.Write([]byte("> give @a minecraft:a\n"))
	collector.Write([]byte("\x1b[36mminecraft:acacia_boat\x1b[0m         \x1b[36mminecraft:exposed_copper_stairs\x1b[0m         \x1b[36mminecraft:polished_blackstone_wall\x1b[0m\n"))
	collector.Write([]byte("\x1b[36mminecraft:acacia_button\x1b[0m\n"))
	collector.Write([]byte("\x1b[32m[22:07:34 INFO]: Gave 1 item\x1b[0m\n"))

	if len(lines) != 1 {
		t.Fatalf("expected only the structured log line, got %d: %#v", len(lines), lines)
	}

	if lines[0] != "\x1b[32m[22:07:34 INFO]: Gave 1 item"+ansi.ResetStyle {
		t.Fatalf("unexpected line: %q", lines[0])
	}
}

func TestTerminalOutputCollectorSuppressesGenericJLineCompletionBurst(t *testing.T) {
	var lines []string
	now := time.Date(2026, 7, 5, 22, 7, 33, 0, time.UTC)
	collector := newTerminalOutputCollector(func(line string) {
		lines = append(lines, line)
	})
	collector.inAutocompleteWindow = func() bool { return false }
	collector.now = func() time.Time { return now }

	collector.Write([]byte("> cloud group\n"))
	collector.Write([]byte("list          info          start          stop\n"))
	collector.Write([]byte("survival\n"))
	collector.Write([]byte("[22:07:34 INFO]: Cloud command ready\n"))

	if len(lines) != 1 {
		t.Fatalf("expected only the structured log line, got %d: %#v", len(lines), lines)
	}

	if lines[0] != "[22:07:34 INFO]: Cloud command ready" {
		t.Fatalf("unexpected line: %q", lines[0])
	}
}

func TestTerminalOutputCollectorSuppressesRedrawnCompletionWithoutPrompt(t *testing.T) {
	var lines []string
	now := time.Date(2026, 7, 5, 22, 7, 33, 0, time.UTC)
	collector := newTerminalOutputCollector(func(line string) {
		lines = append(lines, line)
	})
	collector.inAutocompleteWindow = func() bool { return false }
	collector.now = func() time.Time { return now }

	collector.Write([]byte("\r\x1b[Klobby         proxy         survival\n"))
	collector.Write([]byte("Philip\n"))
	collector.Write([]byte("[22:07:34 INFO]: Player joined\n"))

	if len(lines) != 1 {
		t.Fatalf("expected only the structured log line, got %d: %#v", len(lines), lines)
	}

	if lines[0] != "[22:07:34 INFO]: Player joined" {
		t.Fatalf("unexpected line: %q", lines[0])
	}
}

func TestTerminalOutputCollectorSuppressesRedrawnPromptlessPaperInputEcho(t *testing.T) {
	var lines []string
	now := time.Date(2026, 7, 5, 22, 7, 33, 0, time.UTC)
	collector := newTerminalOutputCollector(func(line string) {
		lines = append(lines, line)
	})
	collector.inAutocompleteWindow = func() bool { return false }
	collector.now = func() time.Time { return now }

	collector.Write([]byte("\r\x1b[Kgive @a minecraft:a\n"))
	collector.Write([]byte("minecraft:acacia_boat         minecraft:exposed_copper_stairs\n"))
	collector.Write([]byte("[22:07:34 INFO]: Gave 1 item\n"))

	if len(lines) != 1 {
		t.Fatalf("expected only the structured log line, got %d: %#v", len(lines), lines)
	}

	if lines[0] != "[22:07:34 INFO]: Gave 1 item" {
		t.Fatalf("unexpected line: %q", lines[0])
	}
}

func TestTerminalOutputCollectorKeepsPlainCommandLikeLineOutsideInteractiveBurst(t *testing.T) {
	var lines []string
	collector := newTerminalOutputCollector(func(line string) {
		lines = append(lines, line)
	})
	collector.inAutocompleteWindow = func() bool { return false }

	collector.Write([]byte("give @a minecraft:a\n"))

	if len(lines) != 1 {
		t.Fatalf("expected 1 line, got %d: %#v", len(lines), lines)
	}

	if lines[0] != "give @a minecraft:a" {
		t.Fatalf("unexpected line: %q", lines[0])
	}
}

func TestTerminalOutputCollectorKeepsStandaloneNamespacedLineOutsideInteractiveBurst(t *testing.T) {
	var lines []string
	collector := newTerminalOutputCollector(func(line string) {
		lines = append(lines, line)
	})
	collector.inAutocompleteWindow = func() bool { return false }

	collector.Write([]byte("minecraft:stone\n"))

	if len(lines) != 1 {
		t.Fatalf("expected 1 line, got %d: %#v", len(lines), lines)
	}

	if lines[0] != "minecraft:stone" {
		t.Fatalf("unexpected line: %q", lines[0])
	}
}

func TestTerminalOutputCollectorKeepsNamespacedStructuredLog(t *testing.T) {
	var lines []string
	collector := newTerminalOutputCollector(func(line string) {
		lines = append(lines, line)
	})
	collector.inAutocompleteWindow = func() bool { return false }

	collector.Write([]byte("[22:07:34 INFO]: Loaded minecraft:stone tag\n"))

	if len(lines) != 1 {
		t.Fatalf("expected 1 line, got %d: %#v", len(lines), lines)
	}

	if lines[0] != "[22:07:34 INFO]: Loaded minecraft:stone tag" {
		t.Fatalf("unexpected line: %q", lines[0])
	}
}

func TestTerminalOutputCollectorPreservesSplitSGRSequence(t *testing.T) {
	var lines []string
	collector := newTerminalOutputCollector(func(line string) {
		lines = append(lines, line)
	})
	collector.inAutocompleteWindow = func() bool { return false }

	collector.Write([]byte("\x1b[3"))
	collector.Write([]byte("1m[12:00:00] [Server thread/ERROR]: Boom\x1b[0m\n"))

	if len(lines) != 1 {
		t.Fatalf("expected 1 line, got %d: %#v", len(lines), lines)
	}

	if lines[0] != "\x1b[31m[12:00:00] [Server thread/ERROR]: Boom"+ansi.ResetStyle {
		t.Fatalf("unexpected line: %q", lines[0])
	}
}
