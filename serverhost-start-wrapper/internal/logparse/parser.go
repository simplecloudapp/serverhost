package logparse

import (
	"regexp"
	"strings"
)

// LogLevel represents the severity of a log message
type LogLevel int

const (
	LevelUnknown LogLevel = iota
	LevelDebug
	LevelInfo
	LevelNotice
	LevelWarning
	LevelError
	LevelCritical
)

// ParsedLine represents a parsed log line with extracted metadata
type ParsedLine struct {
	Raw        string
	Timestamp  string
	Level      LogLevel
	Thread     string
	Message    string
	IsNewEntry bool // True if this line starts a new log entry
}

// MinecraftLogParser parses Minecraft server log output
type MinecraftLogParser struct {
	patterns []*logPattern
}

type logPattern struct {
	name    string
	pattern *regexp.Regexp
	// Capture group indices: 0=full prefix, 1=timestamp, 2=thread, 3=level
	timeIdx   int
	threadIdx int
	levelIdx  int
}

// Common Minecraft log patterns (ordered by specificity)
var defaultPatterns = []*logPattern{
	// Modern Vanilla/Paper/Spigot: [12:34:56] [Server thread/INFO]: Message
	{
		name:      "modern",
		pattern:   regexp.MustCompile(`^\[(\d{2}:\d{2}:\d{2})\] \[([^/]+)/(\w+)\]: (.*)$`),
		timeIdx:   1,
		threadIdx: 2,
		levelIdx:  3,
	},
	// Forge with milliseconds: [12:34:56.789] [Render thread/INFO]: Message
	{
		name:      "forge",
		pattern:   regexp.MustCompile(`^\[(\d{2}:\d{2}:\d{2}\.\d{3})\] \[([^/]+)/(\w+)\]: (.*)$`),
		timeIdx:   1,
		threadIdx: 2,
		levelIdx:  3,
	},
	// Forge with optional channel: [12:34:56.789] [thread/LEVEL] [channel]: Message
	{
		name:      "forge_channel",
		pattern:   regexp.MustCompile(`^\[(\d{2}:\d{2}:\d{2}(?:\.\d{3})?)\] \[([^/]+)/(\w+)\](?: \[[^\]]+\])?: (.*)$`),
		timeIdx:   1,
		threadIdx: 2,
		levelIdx:  3,
	},
	// BungeeCord/Velocity: 12:34:56 [INFO] Message
	{
		name:      "bungee",
		pattern:   regexp.MustCompile(`^(\d{2}:\d{2}:\d{2}) \[(\w+)\] (.*)$`),
		timeIdx:   1,
		threadIdx: 0, // No thread in bungee format
		levelIdx:  2,
	},
	// Old Vanilla: 2024-01-23 12:34:56 [INFO] Message
	{
		name:      "old_vanilla",
		pattern:   regexp.MustCompile(`^(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}) \[(\w+)\] (.*)$`),
		timeIdx:   1,
		threadIdx: 0,
		levelIdx:  2,
	},
	// Bedrock: [2024-01-23 12:34:56 INFO] Message
	{
		name:      "bedrock",
		pattern:   regexp.MustCompile(`^\[(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}) (\w+)\] (.*)$`),
		timeIdx:   1,
		threadIdx: 0,
		levelIdx:  2,
	},
	// Pocketmine: 2024-01-23 [12:34:56.123] [Thread/LEVEL]: Message
	{
		name:      "pocketmine",
		pattern:   regexp.MustCompile(`^(\d{4}-\d{2}-\d{2} \[\d{2}:\d{2}:\d{2}(?:\.\d{3})?\]) \[([^/]+)/(\w+)\]: (.*)$`),
		timeIdx:   1,
		threadIdx: 2,
		levelIdx:  3,
	},
}

// Patterns for detecting continuation lines (not new entries)
var continuationPatterns = []*regexp.Regexp{
	// Stack trace line: "    at java.lang.Thread.run(Thread.java:830)"
	regexp.MustCompile(`^\s+at\s+[\w.$]+\(`),
	// Caused by line
	regexp.MustCompile(`^Caused by:`),
	// "... N more" truncation
	regexp.MustCompile(`^\s*\.\.\.\s*\d+\s+more`),
	// List item continuation: " - item" or " * item"
	regexp.MustCompile(`^\s+[-*]\s+`),
	// Indented continuation (2+ spaces or tab)
	regexp.MustCompile(`^[\t]\s*\S`),
}

// Patterns for lines that look like valid log content (not artifacts)
var validContentPatterns = []*regexp.Regexp{
	// Contains brackets typically found in logs
	regexp.MustCompile(`\[[^\]]+\]`),
	// Contains colon separator (common in key: value logs)
	regexp.MustCompile(`\w+:\s+\S`),
	// Exception class pattern
	regexp.MustCompile(`(?i)^\w+(\.\w+)*(Exception|Error|Throwable)`),
}

func NewMinecraftLogParser() *MinecraftLogParser {
	return &MinecraftLogParser{
		patterns: defaultPatterns,
	}
}

// Parse attempts to parse a log line and extract metadata
func (p *MinecraftLogParser) Parse(line string) *ParsedLine {
	result := &ParsedLine{
		Raw:        line,
		Level:      LevelUnknown,
		IsNewEntry: false,
	}

	// Try each pattern in order
	for _, pat := range p.patterns {
		matches := pat.pattern.FindStringSubmatch(line)
		if matches != nil {
			result.IsNewEntry = true

			if pat.timeIdx > 0 && pat.timeIdx < len(matches) {
				result.Timestamp = matches[pat.timeIdx]
			}
			if pat.threadIdx > 0 && pat.threadIdx < len(matches) {
				result.Thread = matches[pat.threadIdx]
			}
			if pat.levelIdx > 0 && pat.levelIdx < len(matches) {
				result.Level = ParseLevel(matches[pat.levelIdx])
			}
			// Message is typically the last capture group
			if len(matches) > 0 {
				result.Message = matches[len(matches)-1]
			}
			return result
		}
	}

	// Check if this is a continuation line
	if p.IsContinuationLine(line) {
		result.IsNewEntry = false
		result.Message = line
		return result
	}

	// Check if it looks like valid content
	if p.IsValidContent(line) {
		result.IsNewEntry = false
		result.Message = line
		return result
	}

	// Unknown format - treat as potential continuation
	result.IsNewEntry = false
	result.Message = line
	return result
}

// IsContinuationLine checks if a line is a continuation of a previous entry
func (p *MinecraftLogParser) IsContinuationLine(line string) bool {
	for _, pat := range continuationPatterns {
		if pat.MatchString(line) {
			return true
		}
	}
	return false
}

// IsValidContent checks if a line appears to be valid log content
func (p *MinecraftLogParser) IsValidContent(line string) bool {
	trimmed := strings.TrimSpace(line)
	if len(trimmed) == 0 {
		return false
	}

	for _, pat := range validContentPatterns {
		if pat.MatchString(line) {
			return true
		}
	}

	// Lines with reasonable length and alphanumeric content are likely valid
	if len(trimmed) >= 3 {
		alphaCount := 0
		for _, r := range trimmed {
			if (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') {
				alphaCount++
			}
		}
		// If at least 30% alphabetic, likely valid content
		if float64(alphaCount)/float64(len(trimmed)) >= 0.3 {
			return true
		}
	}

	return false
}

// ParseLevel converts a level string to LogLevel
func ParseLevel(s string) LogLevel {
	switch strings.ToUpper(s) {
	case "DEBUG", "FINEST", "FINER", "FINE":
		return LevelDebug
	case "INFO":
		return LevelInfo
	case "NOTICE":
		return LevelNotice
	case "WARN", "WARNING":
		return LevelWarning
	case "ERROR", "SEVERE", "STDERR":
		return LevelError
	case "FATAL", "CRITICAL":
		return LevelCritical
	default:
		return LevelUnknown
	}
}

// String returns a string representation of the log level
func (l LogLevel) String() string {
	switch l {
	case LevelDebug:
		return "DEBUG"
	case LevelInfo:
		return "INFO"
	case LevelNotice:
		return "NOTICE"
	case LevelWarning:
		return "WARN"
	case LevelError:
		return "ERROR"
	case LevelCritical:
		return "FATAL"
	default:
		return "UNKNOWN"
	}
}
