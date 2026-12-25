package process

import (
	"regexp"
	"strings"
	"time"

	"github.com/charmbracelet/x/ansi"

	"serverhost-start-wrapper/internal/input"
	"serverhost-start-wrapper/internal/output"
)

const autocompleteOutputLinger = 1200 * time.Millisecond

var (
	consoleLogPrefixPattern = regexp.MustCompile(`^(?:\[\d{1,2}:\d{2}:\d{2}(?:\.\d+)?\]\s*)?(?:\[[^\]]+/(?:INFO|WARN|WARNING|ERROR|SEVERE|DEBUG|TRACE|FATAL)\]|\[(?:INFO|WARN|WARNING|ERROR|SEVERE|DEBUG|TRACE|FATAL)\]|\d{4}-\d{2}-\d{2}[ T]\d{2}:\d{2}:\d{2}|(?:INFO|WARN|WARNING|ERROR|SEVERE|DEBUG|TRACE|FATAL)\b[:\]])`)
	consoleLogLevelPattern  = regexp.MustCompile(`\b(?:INFO|WARN|WARNING|ERROR|SEVERE|DEBUG|TRACE|FATAL)\b`)
	stackTracePattern       = regexp.MustCompile(`^\s+(?:at |\.{3} \d+ more\b)`)
	namespaceCandidates     = regexp.MustCompile(`\b[a-z0-9_.-]+:[a-z0-9_./-]+\b`)
	completionColumnSpacing = regexp.MustCompile(`\S\s{2,}\S`)
	completionToken         = regexp.MustCompile(`^[A-Za-z0-9_./:@#-]+$`)
)

type terminalCell struct {
	text         string
	style        string
	continuation bool
}

type terminalOutputCollector struct {
	line                      []terminalCell
	cursor                    int
	parser                    *ansi.Parser
	decodeState               byte
	pendingSequence           []byte
	currentStyle              string
	onOutput                  func(string)
	inAutocompleteWindow      func() bool
	now                       func() time.Time
	autocompleteSuppressUntil time.Time
	lineHadTerminalControl    bool
}

func newTerminalOutputCollector(onOutput func(string)) *terminalOutputCollector {
	return &terminalOutputCollector{
		parser:   ansi.NewParser(),
		onOutput: onOutput,
		inAutocompleteWindow: func() bool {
			interceptor := input.GetInstance()
			return interceptor != nil && interceptor.InAutocompleteWindow()
		},
		now: time.Now,
	}
}

func (c *terminalOutputCollector) Write(chunk []byte) {
	for len(chunk) > 0 {
		wasPartial := c.decodeState != ansi.NormalState
		seq, width, n, nextState := ansi.DecodeSequence(chunk, c.decodeState, c.parser)
		if n <= 0 {
			return
		}
		remaining := chunk[n:]

		c.decodeState = nextState
		if wasPartial || nextState != ansi.NormalState {
			c.pendingSequence = append(c.pendingSequence, seq...)
			chunk = remaining
			if nextState != ansi.NormalState {
				continue
			}

			seq = c.pendingSequence
			width = 0
			c.pendingSequence = c.pendingSequence[:0]
		}

		c.processSequence(seq, width)
		chunk = remaining
	}
}

func (c *terminalOutputCollector) Flush() {
	if len(c.pendingSequence) > 0 {
		c.pendingSequence = c.pendingSequence[:0]
		c.decodeState = ansi.NormalState
	}

	if len(c.line) > 0 {
		c.commitLine()
	}
}

func (c *terminalOutputCollector) processSequence(seq []byte, width int) {
	if width > 0 {
		c.writeText(string(seq), width)
		return
	}

	if len(seq) == 0 {
		return
	}

	if len(seq) == 1 {
		c.handleControl(seq[0])
		return
	}

	if ansi.HasCsiPrefix(seq) {
		c.handleCSI(seq)
	}
}

func (c *terminalOutputCollector) handleControl(control byte) {
	switch control {
	case '\n':
		c.commitLine()
	case '\r':
		c.lineHadTerminalControl = true
		c.cursor = 0
	case '\b', '\x7f':
		c.lineHadTerminalControl = true
		if c.cursor > 0 {
			c.cursor--
		}
	case '\t':
		c.lineHadTerminalControl = true
		c.writeText("\t", 1)
	}
}

func (c *terminalOutputCollector) handleCSI(seq []byte) {
	command := ansi.Cmd(c.parser.Command()).Final()
	if command != 'm' {
		c.lineHadTerminalControl = true
	}

	switch command {
	case 'm':
		c.applySGR(seq)
	case 'K':
		c.eraseInLine(c.csiParam(0, 0))
	case 'J':
		c.eraseDisplay(c.csiParam(0, 0))
	case 'C':
		c.moveCursor(c.csiParam(0, 1))
	case 'D':
		c.moveCursor(-c.csiParam(0, 1))
	case 'G':
		col := c.csiParam(0, 1)
		if col < 1 {
			col = 1
		}
		c.cursor = col - 1
	case 'H', 'f':
		col := c.csiParam(1, 1)
		if col < 1 {
			col = 1
		}
		c.cursor = col - 1
	}
}

func (c *terminalOutputCollector) applySGR(seq []byte) {
	params := c.parser.Params()
	if len(params) == 0 {
		c.currentStyle = ""
		return
	}

	hasReset := false
	onlyReset := true
	for _, param := range params {
		value := param.Param(0)
		if value == 0 {
			hasReset = true
		} else {
			onlyReset = false
		}
	}

	if hasReset {
		c.currentStyle = ""
	}
	if !onlyReset {
		c.currentStyle += string(seq)
	}
}

func (c *terminalOutputCollector) csiParam(index int, fallback int) int {
	value, ok := c.parser.Param(index, fallback)
	if !ok {
		return fallback
	}
	return value
}

func (c *terminalOutputCollector) writeText(text string, width int) {
	if width <= 0 {
		return
	}

	for c.cursor > len(c.line) {
		c.line = append(c.line, terminalCell{text: " "})
	}

	for i := 0; i < width; i++ {
		cell := terminalCell{
			style:        c.currentStyle,
			continuation: i > 0,
		}
		if i == 0 {
			cell.text = text
		}

		position := c.cursor + i
		if position < len(c.line) {
			c.line[position] = cell
		} else {
			c.line = append(c.line, cell)
		}
	}

	c.cursor += width
}

func (c *terminalOutputCollector) commitLine() {
	line := c.renderLine()
	hadTerminalControl := c.lineHadTerminalControl
	c.line = c.line[:0]
	c.cursor = 0
	c.lineHadTerminalControl = false
	c.emitLine(line, hadTerminalControl)
}

func (c *terminalOutputCollector) renderLine() string {
	var builder strings.Builder
	activeStyle := ""

	for _, cell := range c.line {
		if cell.continuation {
			continue
		}

		if cell.style != activeStyle {
			if activeStyle != "" {
				builder.WriteString(ansi.ResetStyle)
			}
			if cell.style != "" {
				builder.WriteString(cell.style)
			}
			activeStyle = cell.style
		}

		builder.WriteString(cell.text)
	}

	if activeStyle != "" {
		builder.WriteString(ansi.ResetStyle)
	}

	return builder.String()
}

func (c *terminalOutputCollector) emitLine(line string, hadTerminalControl bool) {
	if c.onOutput == nil {
		return
	}

	line = strings.TrimRight(line, "\r")
	plain := ansi.Strip(line)
	if c.shouldDropLine(line, plain, hadTerminalControl) {
		return
	}
	c.onOutput(line)
}

func (c *terminalOutputCollector) shouldDropLine(original, plain string, hadTerminalControl bool) bool {
	if strings.TrimSpace(plain) == "" ||
		output.IsLikelyANSIGarbage(original, plain) ||
		output.LooksLikeGarbledText(plain) {
		return true
	}

	if looksLikeConsoleLogLine(plain) {
		return false
	}

	if hadTerminalControl {
		c.activateAutocompleteSuppression()
		return true
	}

	if looksLikeInteractiveInputLine(plain) || looksLikeCompletionCandidateLine(plain) {
		c.activateAutocompleteSuppression()
		return true
	}

	if c.autocompleteSuppressionActive() {
		return true
	}

	return looksLikePromptOnlyLine(plain)
}

func (c *terminalOutputCollector) activateAutocompleteSuppression() {
	c.autocompleteSuppressUntil = c.now().Add(autocompleteOutputLinger)
}

func (c *terminalOutputCollector) autocompleteSuppressionActive() bool {
	if c.inAutocompleteWindow != nil && c.inAutocompleteWindow() {
		c.activateAutocompleteSuppression()
		return true
	}

	return !c.autocompleteSuppressUntil.IsZero() && c.now().Before(c.autocompleteSuppressUntil)
}

func (c *terminalOutputCollector) eraseInLine(mode int) {
	switch mode {
	case 1:
		end := c.cursor + 1
		if end > len(c.line) {
			end = len(c.line)
		}
		for i := 0; i < end; i++ {
			c.line[i] = terminalCell{text: " "}
		}
	case 2:
		c.line = c.line[:0]
		c.cursor = 0
		c.currentStyle = ""
	default:
		if c.cursor < len(c.line) {
			c.line = c.line[:c.cursor]
		}
		if c.cursor == 0 {
			c.currentStyle = ""
		}
	}
}

func (c *terminalOutputCollector) eraseDisplay(mode int) {
	if mode == 2 || mode == 3 {
		c.line = c.line[:0]
		c.cursor = 0
		return
	}

	c.eraseInLine(0)
}

func (c *terminalOutputCollector) moveCursor(delta int) {
	c.cursor += delta
	if c.cursor < 0 {
		c.cursor = 0
	}
}

func looksLikePromptOnlyLine(line string) bool {
	trimmed := strings.TrimSpace(line)
	return trimmed == ">" || trimmed == "❯" || trimmed == "$"
}

func looksLikeInteractiveInputLine(line string) bool {
	trimmed := strings.TrimSpace(line)
	if trimmed == "" || looksLikeConsoleLogLine(line) {
		return false
	}

	if strings.HasPrefix(trimmed, "> ") || strings.HasPrefix(trimmed, "❯ ") || strings.HasPrefix(trimmed, "$ ") {
		return true
	}

	if strings.HasPrefix(trimmed, "/") {
		return true
	}

	return false
}

func looksLikeCompletionCandidateLine(line string) bool {
	trimmed := strings.TrimSpace(line)
	if trimmed == "" || looksLikeConsoleLogLine(line) {
		return false
	}

	namespacedTokens := namespaceCandidates.FindAllString(trimmed, -1)
	if len(namespacedTokens) >= 2 {
		return true
	}

	if !completionColumnSpacing.MatchString(line) {
		return false
	}

	fields := strings.Fields(trimmed)
	if len(fields) < 2 {
		return false
	}

	for _, field := range fields {
		if !completionToken.MatchString(strings.Trim(field, ",")) {
			return false
		}
	}

	return true
}

func looksLikeConsoleLogLine(line string) bool {
	trimmed := strings.TrimSpace(line)
	if trimmed == "" {
		return false
	}

	if consoleLogPrefixPattern.MatchString(trimmed) {
		return true
	}

	if stackTracePattern.MatchString(line) ||
		strings.HasPrefix(trimmed, "Caused by:") ||
		strings.HasPrefix(trimmed, "Suppressed:") {
		return true
	}

	return strings.Contains(trimmed, ":") && consoleLogLevelPattern.MatchString(trimmed)
}
