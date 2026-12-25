package input

import (
	"io"
	"sync/atomic"
	"time"
)

// Interceptor wraps an io.Reader to detect TAB keystrokes.
// When TAB is detected, it tracks the timestamp to enable autocomplete filtering.
type Interceptor struct {
	source      io.Reader
	lastTabTime atomic.Value // stores time.Time
	tabWindow   time.Duration
}

// NewInterceptor creates a new Interceptor that wraps the given reader.
// tabWindow specifies how long after a TAB press to consider output as potential autocomplete.
func NewInterceptor(source io.Reader, tabWindow time.Duration) *Interceptor {
	return &Interceptor{
		source:    source,
		tabWindow: tabWindow,
	}
}

// Read implements io.Reader and detects TAB keystrokes (0x09).
func (i *Interceptor) Read(p []byte) (n int, err error) {
	n, err = i.source.Read(p)
	if n > 0 {
		for j := 0; j < n; j++ {
			if p[j] == 0x09 { // TAB character
				i.lastTabTime.Store(time.Now())
			}
		}
	}
	return
}

// InAutocompleteWindow returns true if a TAB was pressed within the configured window.
func (i *Interceptor) InAutocompleteWindow() bool {
	lastTab := i.lastTabTime.Load()
	if lastTab == nil {
		return false
	}
	return time.Since(lastTab.(time.Time)) < i.tabWindow
}

// Global interceptor instance for access from other packages
var instance *Interceptor

// SetInstance sets the global interceptor instance.
func SetInstance(interceptor *Interceptor) {
	instance = interceptor
}

// GetInstance returns the global interceptor instance.
func GetInstance() *Interceptor {
	return instance
}
