package messaging

import (
	"fmt"
	"regexp"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	controllerv2 "buf.build/gen/go/simplecloud/controller/protocolbuffers/go/simplecloud/controller/v2"
	"github.com/charmbracelet/x/ansi"
	"github.com/golang/protobuf/proto"
)

type LogPublisher struct {
	connManager  *ConnectionManager
	networkId    string
	serverId     string
	sequence     atomic.Uint64
	rateLimiter  *LogRateLimiter
	publishQueue chan logDispatch
	queueOnce    sync.Once

	mu                   sync.Mutex
	inStackTrace         bool
	currentTraceId       string
	traceCounter         uint64
	consoleSuppressUntil time.Time
}

const logPublishQueueSize = 1024
const consoleArtifactLinger = 1200 * time.Millisecond

var (
	exceptionStartPattern = regexp.MustCompile(`(?i)^[\w.$]+(?:Exception|Error|Throwable):|^\s*Exception in thread`)
	stackTraceLine        = regexp.MustCompile(`^\s+at\s+[\w.$]+\(`)
	morePattern           = regexp.MustCompile(`(?i)^\s*\.\.\.\s*\d+\s+(?:more|common frames omitted)\s*$`)

	// Patterns to identify valid log lines (should NOT be filtered)
	logTimestampPattern = regexp.MustCompile(`^\[?\d{1,2}:\d{2}(:\d{2})?\]?`)
	logLevelPattern     = regexp.MustCompile(`\b(INFO|WARN|WARNING|ERROR|SEVERE|DEBUG|TRACE|FATAL)\b`)
	minecraftLogPattern = regexp.MustCompile(`^\[.*?/.*?\]`)

	// Pattern to detect tab completion output (multiple spaces between words)
	multiSpacePattern          = regexp.MustCompile(`\S\s{2,}\S`)
	namespaceCandidatesPattern = regexp.MustCompile(`\b[a-z0-9_.-]+:[a-z0-9_./-]+\b`)
	completionTokenPattern     = regexp.MustCompile(`^[A-Za-z0-9_./:@#-]+$`)
)

func NewLogPublisher(connManager *ConnectionManager, networkId, serverId string) *LogPublisher {
	publisher := &LogPublisher{
		connManager: connManager,
		networkId:   networkId,
		serverId:    serverId,
		rateLimiter: NewLogRateLimiter(DefaultLogRateLimiterConfig()),
	}
	publisher.ensureAsyncPublisher()
	return publisher
}

func (p *LogPublisher) Publish(line string) {
	p.publishLine(line, true)
}

func (p *LogPublisher) determineTraceId(line string) string {
	traceId, _ := p.determineTraceDetails(line)
	return traceId
}

func (p *LogPublisher) determineTraceDetails(line string) (traceId string, traceStart bool) {
	p.mu.Lock()
	defer p.mu.Unlock()

	trimmed := strings.TrimSpace(line)

	if p.inStackTrace {
		if p.isStackTraceContinuation(line) {
			return p.currentTraceId, false
		}
		p.inStackTrace = false
		p.currentTraceId = ""
	}

	if p.isCausedByLine(trimmed) || p.isExceptionStart(line) {
		p.inStackTrace = true
		p.traceCounter++
		p.currentTraceId = fmt.Sprintf("trace-%s-%d-%d", p.serverId, time.Now().UnixMilli(), p.traceCounter)
		return p.currentTraceId, true
	}

	return "", false
}

func (p *LogPublisher) isExceptionStart(line string) bool {
	if exceptionStartPattern.MatchString(line) {
		return true
	}

	trimmed := strings.TrimSpace(line)
	if strings.Contains(trimmed, "Exception:") || strings.Contains(trimmed, "Error:") {
		if len(trimmed) > 0 && (trimmed[0] >= 'A' && trimmed[0] <= 'Z') {
			return true
		}
	}

	return false
}

func (p *LogPublisher) isStackTraceContinuation(line string) bool {
	if stackTraceLine.MatchString(line) {
		return true
	}

	if morePattern.MatchString(line) {
		return true
	}

	trimmed := strings.TrimSpace(line)
	if p.isCausedByLine(trimmed) {
		return true
	}

	if strings.HasPrefix(trimmed, "Suppressed:") {
		return true
	}

	if strings.HasPrefix(trimmed, "at ") && strings.Contains(trimmed, "(") && strings.Contains(trimmed, ")") {
		return true
	}

	return false
}

func (p *LogPublisher) isCausedByLine(trimmed string) bool {
	return strings.HasPrefix(trimmed, "Caused by:")
}

var LogPublisherInstance *LogPublisher

func InitLogPublisher(connManager *ConnectionManager, networkId, serverId string) {
	LogPublisherInstance = NewLogPublisher(connManager, networkId, serverId)
}

// PublishRaw publishes a log line without any filtering.
// Use this for log file content which is already clean.
func (p *LogPublisher) PublishRaw(line string) {
	p.publishLine(line, false)
}

func (p *LogPublisher) publishLine(line string, applyConsoleFiltering bool) {
	if Shutdown.IsShuttingDown() {
		return
	}

	p.ensureAsyncPublisher()
	plainLine := ansi.Strip(line)

	if applyConsoleFiltering {
		if p.isConsoleArtifact(plainLine) {
			return
		}
	} else if strings.TrimSpace(plainLine) == "" {
		return
	}

	traceId, traceStart := p.determineTraceDetails(plainLine)
	dispatches := p.rateLimiter.Process(logDispatch{
		message:    line,
		traceId:    traceId,
		traceStart: traceStart,
	})
	for _, dispatch := range dispatches {
		p.enqueueDispatch(dispatch)
	}
}

func (p *LogPublisher) ensureAsyncPublisher() {
	p.queueOnce.Do(func() {
		p.publishQueue = make(chan logDispatch, logPublishQueueSize)
		go p.runPublisher()
	})
}

func (p *LogPublisher) enqueueDispatch(dispatch logDispatch) {
	if Shutdown.IsShuttingDown() {
		return
	}

	if strings.TrimSpace(dispatch.message) == "" {
		return
	}

	select {
	case p.publishQueue <- dispatch:
	default:
		// Drop the log to avoid backpressure from NATS affecting the Minecraft process.
	}
}

func (p *LogPublisher) runPublisher() {
	for dispatch := range p.publishQueue {
		p.publishDispatch(dispatch)
	}
}

func (p *LogPublisher) publishDispatch(dispatch logDispatch) {
	if Shutdown.IsShuttingDown() {
		return
	}

	if strings.TrimSpace(dispatch.message) == "" {
		return
	}

	nc := p.connManager.GetConnection()
	if !IsConnectionHealthy(nc) {
		return
	}

	seq := p.sequence.Add(1) - 1
	timestamp := time.Now().UnixNano()

	logMsg := &controllerv2.LogMessage{
		Timestamp: timestamp,
		Sequence:  seq,
		TraceId:   dispatch.traceId,
		Message:   dispatch.message,
	}

	data, err := proto.Marshal(logMsg)
	if err != nil {
		return
	}

	subject := fmt.Sprintf("%s.server.%s.logs", p.networkId, p.serverId)
	_ = nc.Publish(subject, data)
}

// isConsoleArtifact detects console artifacts that should not be logged. The
// caller passes a plain, ANSI-stripped copy so colored PTY lines can still be
// published unchanged after classification.
func (p *LogPublisher) isConsoleArtifact(line string) bool {
	trimmed := strings.TrimSpace(line)

	// Empty lines - always filter
	if len(trimmed) == 0 {
		return true
	}

	// Valid log lines (with timestamps, log levels) always pass through first
	if p.isValidLogLine(trimmed) {
		return false
	}

	if p.consoleArtifactSuppressionActive() {
		return true
	}

	// Lines starting with whitespace might be autocomplete fragments OR valid continuation lines
	if len(line) > 0 && (line[0] == ' ' || line[0] == '\t') {
		trimmedLeft := strings.TrimLeft(line, " \t")
		// Allow list continuation lines (e.g., " - plugin (1.0), another (2.0)")
		if strings.HasPrefix(trimmedLeft, "- ") || strings.HasPrefix(trimmedLeft, "* ") {
			return false
		}
		// Allow stack trace lines (at com.example.Class.method)
		if strings.HasPrefix(trimmedLeft, "at ") {
			return false
		}
		// Allow "Caused by:" lines
		if strings.HasPrefix(trimmedLeft, "Caused by:") {
			return false
		}
		// Allow "... N more" lines
		if morePattern.MatchString(trimmedLeft) {
			return false
		}
		// Allow lines that look like content (have reasonable alpha ratio)
		if p.looksLikeContent(trimmedLeft) {
			return false
		}
		// Filter other whitespace-prefixed lines (autocomplete fragments)
		return true
	}

	// Filter lines that are only prompt/special characters (e.g., ">", "> >", ">>>")
	if p.isOnlyPromptChars(trimmed) {
		return true
	}

	// Filter prompt followed by garbage (e.g., ">....", ">...", ">.")
	// These are cursor artifacts, not real commands
	if p.isPromptGarbage(trimmed) {
		return true
	}

	// Filter terminal cursor/command feedback (e.g., "give @a test<--[HERE]")
	if strings.Contains(trimmed, "<--[HERE]") {
		return true
	}

	// Command echoes are terminal UI, not server logs.
	if p.isCommandEcho(trimmed) {
		p.activateConsoleArtifactSuppression()
		return true
	}

	if strings.HasPrefix(trimmed, "/") {
		p.activateConsoleArtifactSuppression()
		return true
	}

	if p.isCompletionCandidateLine(line) {
		p.activateConsoleArtifactSuppression()
		return true
	}

	// Multiple spaces between words WITHOUT brackets/colons = likely tab completion suggestions
	if multiSpacePattern.MatchString(trimmed) && !strings.Contains(trimmed, "[") && !strings.Contains(trimmed, ":") {
		p.activateConsoleArtifactSuppression()
		return true
	}

	// Default: allow the line through (better to have false positives than miss logs)
	return false
}

func (p *LogPublisher) activateConsoleArtifactSuppression() {
	p.mu.Lock()
	defer p.mu.Unlock()

	p.consoleSuppressUntil = time.Now().Add(consoleArtifactLinger)
}

func (p *LogPublisher) consoleArtifactSuppressionActive() bool {
	p.mu.Lock()
	defer p.mu.Unlock()

	return !p.consoleSuppressUntil.IsZero() && time.Now().Before(p.consoleSuppressUntil)
}

func (p *LogPublisher) isCompletionCandidateLine(line string) bool {
	trimmed := strings.TrimSpace(line)
	if trimmed == "" || p.isValidLogLine(trimmed) {
		return false
	}

	if len(namespaceCandidatesPattern.FindAllString(trimmed, -1)) >= 2 {
		return true
	}

	if !multiSpacePattern.MatchString(line) {
		return false
	}

	fields := strings.Fields(trimmed)
	if len(fields) < 2 {
		return false
	}

	for _, field := range fields {
		if !completionTokenPattern.MatchString(strings.Trim(field, ",")) {
			return false
		}
	}

	return true
}

// looksLikeContent checks if a line appears to be real content vs garbage
func (p *LogPublisher) looksLikeContent(line string) bool {
	if len(line) < 3 {
		return false
	}

	// Count alphabetic characters
	alphaCount := 0
	for _, r := range line {
		if (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') {
			alphaCount++
		}
	}

	// If at least 40% alphabetic, likely valid content
	return float64(alphaCount)/float64(len(line)) >= 0.4
}

// isCommandEcho checks if the line is a COMPLETE command echo (e.g., "> give @a diamond")
// Filters out partial inputs like "> sa" while typing
func (p *LogPublisher) isCommandEcho(line string) bool {
	// Must start with "> " and have actual command content after
	if !strings.HasPrefix(line, "> ") {
		return false
	}

	content := strings.TrimPrefix(line, "> ")
	content = strings.TrimSpace(content)

	// Must have substantial content (not partial input like "sa")
	if len(content) < 4 {
		return false
	}

	// A complete command usually has a space (command + args) or is a known short command
	// Single words under 8 chars without spaces are likely partial input
	if !strings.Contains(content, " ") && len(content) < 8 {
		return false
	}

	// Check if content starts with a letter (actual command)
	for _, r := range content {
		if (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') {
			return true
		}
		if r != '.' && r != ' ' {
			break
		}
	}

	return false
}

// isPromptGarbage checks if line is a prompt followed by garbage characters
// e.g., ">....", ">..", ">." - these are cursor/display artifacts
func (p *LogPublisher) isPromptGarbage(line string) bool {
	if !strings.HasPrefix(line, ">") {
		return false
	}

	// Get content after ">"
	content := strings.TrimPrefix(line, ">")
	content = strings.TrimSpace(content)

	// If content is only dots, it's garbage
	for _, r := range content {
		if r != '.' {
			return false
		}
	}

	return len(content) > 0
}

// isOnlyPromptChars checks if the line contains only prompt-like characters
// e.g., ">", ">>>", "> > >", "$", "#", etc.
func (p *LogPublisher) isOnlyPromptChars(line string) bool {
	// Remove all spaces
	noSpaces := strings.ReplaceAll(line, " ", "")
	if len(noSpaces) == 0 {
		return true
	}

	// Check if it's only made of prompt characters
	for _, r := range noSpaces {
		if r != '>' && r != '$' && r != '#' && r != '%' && r != ':' {
			return false
		}
	}
	return true
}

// isValidLogLine checks if the line has characteristics of a genuine log message
// This focuses on structured log formats that are clearly not console noise
func (p *LogPublisher) isValidLogLine(line string) bool {
	// Has a timestamp prefix like [12:34:56] or 12:34:56
	if logTimestampPattern.MatchString(line) {
		return true
	}

	// Has a log level indicator (INFO, WARN, ERROR, etc.)
	if logLevelPattern.MatchString(line) {
		return true
	}

	// Log format like [Something/LEVEL] or [Something]
	if minecraftLogPattern.MatchString(line) {
		return true
	}

	return false
}
