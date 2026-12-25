package messaging

import (
	"sync"
	"time"
)

const defaultRateLimitNotice = "[Start-Wrapper] Log stream is rate-limited due to high output volume. Live forwarding is paused and sampled logs will be sent periodically."

type LogRateLimiterConfig struct {
	HighPerMinute        int
	HighPerTenMinutes    int
	LowPerMinute         int
	LowPerTenMinutes     int
	SampleBatchSize      int
	MaxBufferedMessages  int
	InitialFlushInterval time.Duration
	EscalationAfter      time.Duration
	EscalatedFlushAfter  time.Duration
	NoticeMessage        string
}

func DefaultLogRateLimiterConfig() LogRateLimiterConfig {
	return LogRateLimiterConfig{
		HighPerMinute:        1800,
		HighPerTenMinutes:    9000,
		LowPerMinute:         600,
		LowPerTenMinutes:     3000,
		SampleBatchSize:      600,
		MaxBufferedMessages:  6000,
		InitialFlushInterval: time.Minute,
		EscalationAfter:      5 * time.Minute,
		EscalatedFlushAfter:  5 * time.Minute,
		NoticeMessage:        defaultRateLimitNotice,
	}
}

type logDispatch struct {
	message    string
	traceId    string
	traceStart bool
	synthetic  bool
}

type LogRateLimiter struct {
	mu sync.Mutex

	config LogRateLimiterConfig
	clock  func() time.Time

	perMinuteCounter    slidingWindowCounter
	perTenMinuteCounter slidingWindowCounter

	throttled        bool
	throttledSince   time.Time
	nextFlushAt      time.Time
	bufferedMessages []logDispatch
}

func NewLogRateLimiter(config LogRateLimiterConfig) *LogRateLimiter {
	return NewLogRateLimiterWithClock(config, time.Now)
}

func NewLogRateLimiterWithClock(config LogRateLimiterConfig, clock func() time.Time) *LogRateLimiter {
	config = sanitizeRateLimiterConfig(config)
	if clock == nil {
		clock = time.Now
	}

	return &LogRateLimiter{
		config: config,
		clock:  clock,
		perMinuteCounter: slidingWindowCounter{
			window: time.Minute,
		},
		perTenMinuteCounter: slidingWindowCounter{
			window: 10 * time.Minute,
		},
		bufferedMessages: make([]logDispatch, 0, config.SampleBatchSize),
	}
}

func (l *LogRateLimiter) Process(entry logDispatch) []logDispatch {
	now := l.clock()

	l.mu.Lock()
	defer l.mu.Unlock()

	l.perMinuteCounter.Add(now)
	l.perTenMinuteCounter.Add(now)

	if l.throttled {
		if l.shouldRecover(now) {
			l.disableThrottling()
			return []logDispatch{entry}
		}

		l.bufferLine(entry)
		if l.shouldFlush(now) {
			return l.flushBuffered(now)
		}
		return nil
	}

	if l.shouldThrottle(now) {
		l.enableThrottling(now)
		l.bufferLine(entry)
		return []logDispatch{{
			message:   l.config.NoticeMessage,
			synthetic: true,
		}}
	}

	return []logDispatch{entry}
}

func (l *LogRateLimiter) shouldThrottle(now time.Time) bool {
	return l.perMinuteCounter.Count(now) >= l.config.HighPerMinute ||
		l.perTenMinuteCounter.Count(now) >= l.config.HighPerTenMinutes
}

func (l *LogRateLimiter) shouldRecover(now time.Time) bool {
	return l.perMinuteCounter.Count(now) < l.config.LowPerMinute &&
		l.perTenMinuteCounter.Count(now) < l.config.LowPerTenMinutes
}

func (l *LogRateLimiter) enableThrottling(now time.Time) {
	l.throttled = true
	l.throttledSince = now
	l.bufferedMessages = l.bufferedMessages[:0]
	l.nextFlushAt = now.Add(l.config.InitialFlushInterval)
}

func (l *LogRateLimiter) disableThrottling() {
	l.throttled = false
	l.throttledSince = time.Time{}
	l.nextFlushAt = time.Time{}
	l.bufferedMessages = l.bufferedMessages[:0]
}

func (l *LogRateLimiter) shouldFlush(now time.Time) bool {
	if len(l.bufferedMessages) == 0 || l.nextFlushAt.IsZero() {
		return false
	}
	return !now.Before(l.nextFlushAt)
}

func (l *LogRateLimiter) flushBuffered(now time.Time) []logDispatch {
	out := l.selectClosedFlushEntries()
	l.bufferedMessages = l.bufferedMessages[:0]
	l.scheduleNextFlush(now)
	return out
}

func (l *LogRateLimiter) scheduleNextFlush(now time.Time) {
	phaseSwitch := l.throttledSince.Add(l.config.EscalationAfter)
	if now.Before(phaseSwitch) {
		next := now.Add(l.config.InitialFlushInterval)
		if next.After(phaseSwitch) {
			next = phaseSwitch
		}
		l.nextFlushAt = next
		return
	}

	l.nextFlushAt = now.Add(l.config.EscalatedFlushAfter)
}

func (l *LogRateLimiter) bufferLine(entry logDispatch) {
	l.bufferedMessages = append(l.bufferedMessages, entry)
	l.trimBufferedWindow()
}

func (l *LogRateLimiter) trimBufferedWindow() {
	target := l.config.SampleBatchSize
	if target <= 0 || len(l.bufferedMessages) <= target {
		l.enforceMaxBufferedMessages()
		return
	}

	baseStart := len(l.bufferedMessages) - target
	cut := baseStart

	// If the 600-line boundary lands inside a trace, keep additional older lines
	// so the first kept trace can still be complete when possible.
	if cut > 0 {
		traceIdAtCut := l.bufferedMessages[cut].traceId
		if traceIdAtCut != "" {
			for cut > 0 && l.bufferedMessages[cut-1].traceId == traceIdAtCut {
				cut--
			}
		}
	}

	if cut > 0 {
		l.bufferedMessages = l.bufferedMessages[cut:]
	}

	l.enforceMaxBufferedMessages()
}

func (l *LogRateLimiter) enforceMaxBufferedMessages() {
	max := l.config.MaxBufferedMessages
	if max <= 0 || len(l.bufferedMessages) <= max {
		return
	}

	excess := len(l.bufferedMessages) - max
	l.bufferedMessages = l.bufferedMessages[excess:]
}

func (l *LogRateLimiter) selectClosedFlushEntries() []logDispatch {
	out := make([]logDispatch, 0, len(l.bufferedMessages))

	for i := 0; i < len(l.bufferedMessages); {
		entry := l.bufferedMessages[i]
		if entry.traceId == "" {
			out = append(out, entry)
			i++
			continue
		}

		j := i
		for j+1 < len(l.bufferedMessages) && l.bufferedMessages[j+1].traceId == entry.traceId {
			j++
		}

		traceHasStart := l.bufferedMessages[i].traceStart
		traceClosedInBuffer := j < len(l.bufferedMessages)-1 && l.bufferedMessages[j+1].traceId != entry.traceId
		if traceHasStart && traceClosedInBuffer {
			out = append(out, l.bufferedMessages[i:j+1]...)
		}

		i = j + 1
	}

	return out
}

func sanitizeRateLimiterConfig(config LogRateLimiterConfig) LogRateLimiterConfig {
	if config.HighPerMinute <= 0 {
		config.HighPerMinute = 1800
	}
	if config.HighPerTenMinutes <= 0 {
		config.HighPerTenMinutes = 9000
	}
	if config.LowPerMinute <= 0 {
		config.LowPerMinute = 600
	}
	if config.LowPerTenMinutes <= 0 {
		config.LowPerTenMinutes = 3000
	}
	if config.SampleBatchSize <= 0 {
		config.SampleBatchSize = 600
	}
	if config.MaxBufferedMessages <= 0 {
		config.MaxBufferedMessages = 6000
	}
	if config.MaxBufferedMessages < config.SampleBatchSize {
		config.MaxBufferedMessages = config.SampleBatchSize
	}
	if config.InitialFlushInterval <= 0 {
		config.InitialFlushInterval = time.Minute
	}
	if config.EscalationAfter <= 0 {
		config.EscalationAfter = 5 * time.Minute
	}
	if config.EscalatedFlushAfter <= 0 {
		config.EscalatedFlushAfter = 5 * time.Minute
	}
	if config.NoticeMessage == "" {
		config.NoticeMessage = defaultRateLimitNotice
	}

	return config
}

type slidingWindowCounter struct {
	window  time.Duration
	total   int
	buckets []counterBucket
}

type counterBucket struct {
	second int64
	count  int
}

func (c *slidingWindowCounter) Add(now time.Time) int {
	second := now.Unix()
	if len(c.buckets) > 0 && c.buckets[len(c.buckets)-1].second == second {
		c.buckets[len(c.buckets)-1].count++
	} else {
		c.buckets = append(c.buckets, counterBucket{
			second: second,
			count:  1,
		})
	}
	c.total++
	c.prune(second)
	return c.total
}

func (c *slidingWindowCounter) Count(now time.Time) int {
	c.prune(now.Unix())
	return c.total
}

func (c *slidingWindowCounter) prune(currentSecond int64) {
	windowSeconds := int64(c.window / time.Second)
	if windowSeconds <= 0 {
		windowSeconds = 1
	}

	cutoff := currentSecond - windowSeconds + 1
	removeCount := 0
	removedTotal := 0
	for _, bucket := range c.buckets {
		if bucket.second >= cutoff {
			break
		}
		removeCount++
		removedTotal += bucket.count
	}

	if removeCount > 0 {
		c.buckets = c.buckets[removeCount:]
		c.total -= removedTotal
		if c.total < 0 {
			c.total = 0
		}
	}
}
