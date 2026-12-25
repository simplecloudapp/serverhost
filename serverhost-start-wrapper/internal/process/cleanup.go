package process

import (
	"os"
	"os/signal"
	"sync"
)

// CleanupGroup manages cleanup of multiple resources with guaranteed execution.
// Cleanups are executed in LIFO (last-in-first-out) order, similar to defer statements.
type CleanupGroup struct {
	mu       sync.Mutex
	cleanups []func()
	closed   bool
}

// NewCleanupGroup creates a new cleanup group.
func NewCleanupGroup() *CleanupGroup {
	return &CleanupGroup{}
}

// Add registers a cleanup function to be called on Close.
// Cleanups are called in reverse order (LIFO).
// Returns false if the group has already been closed.
func (cg *CleanupGroup) Add(cleanup func()) bool {
	cg.mu.Lock()
	defer cg.mu.Unlock()

	if cg.closed {
		return false
	}

	cg.cleanups = append(cg.cleanups, cleanup)
	return true
}

// Close executes all cleanup functions in reverse order.
// Safe to call multiple times - subsequent calls are no-ops.
func (cg *CleanupGroup) Close() {
	cg.mu.Lock()
	if cg.closed {
		cg.mu.Unlock()
		return
	}
	cg.closed = true
	cleanups := cg.cleanups
	cg.cleanups = nil
	cg.mu.Unlock()

	// Execute cleanups in reverse order (LIFO)
	for i := len(cleanups) - 1; i >= 0; i-- {
		cleanups[i]()
	}
}

// SignalHandler wraps signal handling with proper cleanup.
// It forwards received signals to a callback function and can be cleanly stopped.
type SignalHandler struct {
	sigChan chan os.Signal
	done    chan struct{}
	stopped bool
	mu      sync.Mutex
}

// NewSignalHandler creates a signal handler that forwards signals to the callback.
// The handler starts immediately and runs in a goroutine until Stop is called.
func NewSignalHandler(signals []os.Signal, callback func(os.Signal)) *SignalHandler {
	sh := &SignalHandler{
		sigChan: make(chan os.Signal, 1),
		done:    make(chan struct{}),
	}

	signal.Notify(sh.sigChan, signals...)

	go func() {
		for {
			select {
			case <-sh.done:
				return
			case sig, ok := <-sh.sigChan:
				if !ok {
					return
				}
				callback(sig)
			}
		}
	}()

	return sh
}

// Stop cleanly shuts down the signal handler.
// Safe to call multiple times - subsequent calls are no-ops.
func (sh *SignalHandler) Stop() {
	sh.mu.Lock()
	if sh.stopped {
		sh.mu.Unlock()
		return
	}
	sh.stopped = true
	sh.mu.Unlock()

	signal.Stop(sh.sigChan)
	close(sh.done)
}

// Trigger manually triggers the signal handler with the given signal.
// This is useful for triggering initial actions (e.g., SIGWINCH for terminal resize).
func (sh *SignalHandler) Trigger(sig os.Signal) {
	sh.mu.Lock()
	stopped := sh.stopped
	sh.mu.Unlock()

	if stopped {
		return
	}

	select {
	case sh.sigChan <- sig:
	default:
		// Channel full, skip
	}
}
