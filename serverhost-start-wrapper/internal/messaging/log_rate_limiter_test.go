package messaging

import (
	"fmt"
	"testing"
	"time"
)

func TestLogRateLimiter_EntersThrottleAndEmitsSingleNotice(t *testing.T) {
	clock := newFakeClock(time.Unix(1_700_000_000, 0))
	limiter := NewLogRateLimiterWithClock(LogRateLimiterConfig{
		HighPerMinute:        3,
		HighPerTenMinutes:    10,
		LowPerMinute:         1,
		LowPerTenMinutes:     2,
		SampleBatchSize:      2,
		InitialFlushInterval: time.Minute,
		EscalationAfter:      5 * time.Minute,
		EscalatedFlushAfter:  5 * time.Minute,
		NoticeMessage:        "LIMITED",
	}, clock.Now)

	assertDispatch(t, limiter.Process(entry("a")), []string{"a"}, []bool{false})
	assertDispatch(t, limiter.Process(entry("b")), []string{"b"}, []bool{false})
	assertDispatch(t, limiter.Process(entry("c")), []string{"LIMITED"}, []bool{true})
	assertDispatch(t, limiter.Process(entry("d")), nil, nil)
	assertDispatch(t, limiter.Process(entry("e")), nil, nil)
}

func TestLogRateLimiter_FlushesSampledMessagesEveryMinuteForFirstPhase(t *testing.T) {
	clock := newFakeClock(time.Unix(1_700_000_000, 0))
	limiter := NewLogRateLimiterWithClock(LogRateLimiterConfig{
		HighPerMinute:        3,
		HighPerTenMinutes:    10,
		LowPerMinute:         1, // keep throttling for this test
		LowPerTenMinutes:     1, // keep throttling for this test
		SampleBatchSize:      2,
		InitialFlushInterval: time.Minute,
		EscalationAfter:      5 * time.Minute,
		EscalatedFlushAfter:  5 * time.Minute,
		NoticeMessage:        "LIMITED",
	}, clock.Now)

	assertDispatch(t, limiter.Process(entry("a")), []string{"a"}, []bool{false})
	assertDispatch(t, limiter.Process(entry("b")), []string{"b"}, []bool{false})
	assertDispatch(t, limiter.Process(entry("c")), []string{"LIMITED"}, []bool{true})
	assertDispatch(t, limiter.Process(entry("d")), nil, nil)
	assertDispatch(t, limiter.Process(entry("e")), nil, nil)

	clock.Advance(time.Minute)
	assertDispatch(t, limiter.Process(entry("f")), []string{"e", "f"}, []bool{false, false})
}

func TestLogRateLimiter_SwitchesToFiveMinuteFlushAfterFiveMinutes(t *testing.T) {
	clock := newFakeClock(time.Unix(1_700_000_000, 0))
	limiter := NewLogRateLimiterWithClock(LogRateLimiterConfig{
		HighPerMinute:        1, // throttle immediately
		HighPerTenMinutes:    100,
		LowPerMinute:         1, // keep throttling for this test
		LowPerTenMinutes:     1, // keep throttling for this test
		SampleBatchSize:      2,
		InitialFlushInterval: time.Minute,
		EscalationAfter:      5 * time.Minute,
		EscalatedFlushAfter:  5 * time.Minute,
		NoticeMessage:        "LIMITED",
	}, clock.Now)

	assertDispatch(t, limiter.Process(entry("a")), []string{"LIMITED"}, []bool{true})

	clock.Advance(time.Minute)
	assertDispatch(t, limiter.Process(entry("m1")), []string{"a", "m1"}, []bool{false, false})

	clock.Advance(time.Minute)
	assertDispatch(t, limiter.Process(entry("m2")), []string{"m2"}, []bool{false})

	clock.Advance(time.Minute)
	assertDispatch(t, limiter.Process(entry("m3")), []string{"m3"}, []bool{false})

	clock.Advance(time.Minute)
	assertDispatch(t, limiter.Process(entry("m4")), []string{"m4"}, []bool{false})

	clock.Advance(time.Minute)
	assertDispatch(t, limiter.Process(entry("m5")), []string{"m5"}, []bool{false})

	clock.Advance(time.Minute)
	assertDispatch(t, limiter.Process(entry("m6")), nil, nil)

	clock.Advance(4 * time.Minute)
	assertDispatch(t, limiter.Process(entry("m10")), []string{"m6", "m10"}, []bool{false, false})
}

func TestLogRateLimiter_RecoversWithLowerThresholdsAndCanThrottleAgain(t *testing.T) {
	clock := newFakeClock(time.Unix(1_700_000_000, 0))
	limiter := NewLogRateLimiterWithClock(LogRateLimiterConfig{
		HighPerMinute:        3,
		HighPerTenMinutes:    6,
		LowPerMinute:         2,
		LowPerTenMinutes:     4,
		SampleBatchSize:      2,
		InitialFlushInterval: time.Minute,
		EscalationAfter:      5 * time.Minute,
		EscalatedFlushAfter:  5 * time.Minute,
		NoticeMessage:        "LIMITED",
	}, clock.Now)

	assertDispatch(t, limiter.Process(entry("a")), []string{"a"}, []bool{false})
	assertDispatch(t, limiter.Process(entry("b")), []string{"b"}, []bool{false})
	assertDispatch(t, limiter.Process(entry("c")), []string{"LIMITED"}, []bool{true})

	clock.Advance(11 * time.Minute)
	assertDispatch(t, limiter.Process(entry("d")), []string{"d"}, []bool{false})
	assertDispatch(t, limiter.Process(entry("e")), []string{"e"}, []bool{false})
	assertDispatch(t, limiter.Process(entry("f")), []string{"LIMITED"}, []bool{true})
}

func TestLogRateLimiter_PreservesTraceIdsInBufferedFlush(t *testing.T) {
	clock := newFakeClock(time.Unix(1_700_000_000, 0))
	limiter := NewLogRateLimiterWithClock(LogRateLimiterConfig{
		HighPerMinute:        2,
		HighPerTenMinutes:    10,
		LowPerMinute:         1,
		LowPerTenMinutes:     1,
		SampleBatchSize:      10,
		InitialFlushInterval: time.Minute,
		EscalationAfter:      5 * time.Minute,
		EscalatedFlushAfter:  5 * time.Minute,
		NoticeMessage:        "LIMITED",
	}, clock.Now)

	limiter.Process(entry("n1"))
	assertDispatch(t, limiter.Process(entry("n2")), []string{"LIMITED"}, []bool{true})

	limiter.Process(traceStart("a", "t1"))
	limiter.Process(traceContinue("b", "t1"))
	limiter.Process(entry("after-trace-closing"))

	clock.Advance(time.Minute)
	got := limiter.Process(entry("tick"))
	if len(got) != 5 {
		t.Fatalf("unexpected dispatch count: got %d want %d", len(got), 5)
	}
	if got[1].traceId != "t1" || got[2].traceId != "t1" {
		t.Fatalf("unexpected trace ids in flush: got [%q %q]", got[1].traceId, got[2].traceId)
	}
}

func TestLogRateLimiter_FlushIncludesOnlyClosedCompleteTraces(t *testing.T) {
	clock := newFakeClock(time.Unix(1_700_000_000, 0))
	limiter := NewLogRateLimiterWithClock(LogRateLimiterConfig{
		HighPerMinute:        1, // throttle immediately
		HighPerTenMinutes:    100,
		LowPerMinute:         1,
		LowPerTenMinutes:     1,
		SampleBatchSize:      20,
		InitialFlushInterval: time.Minute,
		EscalationAfter:      5 * time.Minute,
		EscalatedFlushAfter:  5 * time.Minute,
		NoticeMessage:        "LIMITED",
	}, clock.Now)

	assertDispatch(t, limiter.Process(traceContinue("old-mid", "old")), []string{"LIMITED"}, []bool{true})
	limiter.Process(traceContinue("old-end", "old"))
	limiter.Process(traceStart("t1-start", "t1"))
	limiter.Process(traceContinue("t1-line", "t1"))
	limiter.Process(entry("after-t1"))
	limiter.Process(traceStart("t2-start", "t2"))
	limiter.Process(traceContinue("t2-line", "t2"))

	clock.Advance(time.Minute)
	got := limiter.Process(traceContinue("t2-tail", "t2"))
	assertDispatch(t, got, []string{"t1-start", "t1-line", "after-t1"}, []bool{false, false, false})
}

func TestLogRateLimiter_WidensBufferToKeepTraceStartAtSampleBoundary(t *testing.T) {
	clock := newFakeClock(time.Unix(1_700_000_000, 0))
	limiter := NewLogRateLimiterWithClock(LogRateLimiterConfig{
		HighPerMinute:        1, // throttle immediately
		HighPerTenMinutes:    100,
		LowPerMinute:         1,
		LowPerTenMinutes:     1,
		SampleBatchSize:      3,
		MaxBufferedMessages:  10,
		InitialFlushInterval: time.Minute,
		EscalationAfter:      5 * time.Minute,
		EscalatedFlushAfter:  5 * time.Minute,
		NoticeMessage:        "LIMITED",
	}, clock.Now)

	assertDispatch(t, limiter.Process(traceStart("t1-start", "t1")), []string{"LIMITED"}, []bool{true})
	limiter.Process(traceContinue("t1-line-1", "t1"))
	limiter.Process(traceContinue("t1-line-2", "t1"))
	limiter.Process(entry("after-t1"))

	clock.Advance(time.Minute)
	got := limiter.Process(entry("tick"))
	assertDispatch(t, got, []string{"t1-start", "t1-line-1", "t1-line-2", "after-t1", "tick"}, []bool{false, false, false, false, false})
}

func TestLogRateLimiter_VeryLongTraceBeyondMaxBufferDoesNotCrash(t *testing.T) {
	clock := newFakeClock(time.Unix(1_700_000_000, 0))
	limiter := NewLogRateLimiterWithClock(LogRateLimiterConfig{
		HighPerMinute:        1, // throttle immediately
		HighPerTenMinutes:    100,
		LowPerMinute:         1,
		LowPerTenMinutes:     1,
		SampleBatchSize:      600,
		MaxBufferedMessages:  6000,
		InitialFlushInterval: time.Minute,
		EscalationAfter:      5 * time.Minute,
		EscalatedFlushAfter:  5 * time.Minute,
		NoticeMessage:        "LIMITED",
	}, clock.Now)

	assertDispatch(t, limiter.Process(traceStart("trace-start", "very-long-trace")), []string{"LIMITED"}, []bool{true})
	for i := 0; i < 7000; i++ {
		limiter.Process(traceContinue(fmt.Sprintf("trace-line-%d", i), "very-long-trace"))
	}

	clock.Advance(time.Minute)
	got := limiter.Process(entry("after-trace"))
	assertDispatch(t, got, []string{"after-trace"}, []bool{false})
}

func entry(message string) logDispatch {
	return logDispatch{message: message}
}

func traceStart(message, traceID string) logDispatch {
	return logDispatch{
		message:    message,
		traceId:    traceID,
		traceStart: true,
	}
}

func traceContinue(message, traceID string) logDispatch {
	return logDispatch{
		message:    message,
		traceId:    traceID,
		traceStart: false,
	}
}

func assertDispatch(t *testing.T, got []logDispatch, expectedMessages []string, expectedSynthetic []bool) {
	t.Helper()

	if len(got) != len(expectedMessages) {
		t.Fatalf("unexpected dispatch count: got %d want %d", len(got), len(expectedMessages))
	}

	for i := range got {
		if got[i].message != expectedMessages[i] {
			t.Fatalf("unexpected message at index %d: got %q want %q", i, got[i].message, expectedMessages[i])
		}
		if got[i].synthetic != expectedSynthetic[i] {
			t.Fatalf("unexpected synthetic flag at index %d: got %v want %v", i, got[i].synthetic, expectedSynthetic[i])
		}
	}
}

type fakeClock struct {
	current time.Time
}

func newFakeClock(start time.Time) *fakeClock {
	return &fakeClock{current: start}
}

func (f *fakeClock) Now() time.Time {
	return f.current
}

func (f *fakeClock) Advance(d time.Duration) {
	f.current = f.current.Add(d)
}
