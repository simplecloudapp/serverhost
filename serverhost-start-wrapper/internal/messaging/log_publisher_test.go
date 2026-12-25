package messaging

import "testing"

func TestLogPublisherFiltersInteractiveConsoleArtifacts(t *testing.T) {
	publisher := &LogPublisher{}

	tests := []string{
		"> give @a minecraft:a",
		"give @a minecraft:a",
		"minecraft:acacia_boat         minecraft:exposed_copper_stairs",
		"minecraft:acacia_button",
	}

	for _, line := range tests {
		if !publisher.isConsoleArtifact(line) {
			t.Fatalf("expected artifact to be filtered: %q", line)
		}
	}
}

func TestLogPublisherFiltersGenericCompletionBurst(t *testing.T) {
	publisher := &LogPublisher{}

	tests := []string{
		"> cloud group",
		"list          info          start          stop",
		"survival",
	}

	for _, line := range tests {
		if !publisher.isConsoleArtifact(line) {
			t.Fatalf("expected artifact to be filtered: %q", line)
		}
	}
}

func TestLogPublisherKeepsStandaloneNamespacedLineOutsideInteractiveBurst(t *testing.T) {
	publisher := &LogPublisher{}
	line := "minecraft:stone"

	if publisher.isConsoleArtifact(line) {
		t.Fatalf("expected standalone line to pass outside interactive burst: %q", line)
	}
}

func TestLogPublisherKeepsPlainCommandLikeLineOutsideInteractiveBurst(t *testing.T) {
	publisher := &LogPublisher{}
	line := "give @a minecraft:a"

	if publisher.isConsoleArtifact(line) {
		t.Fatalf("expected standalone command-like line to pass outside interactive burst: %q", line)
	}
}

func TestLogPublisherKeepsNamespacedStructuredLog(t *testing.T) {
	publisher := &LogPublisher{}
	line := "[22:07:34 INFO]: Loaded minecraft:stone tag"

	if publisher.isConsoleArtifact(line) {
		t.Fatalf("expected structured log to pass: %q", line)
	}
}
