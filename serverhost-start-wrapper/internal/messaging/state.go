package messaging

import "sync"

type ShutdownState struct {
	mu           sync.Mutex
	shuttingDown bool
}

func (s *ShutdownState) MarkShuttingDown() {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.shuttingDown = true
}

func (s *ShutdownState) IsShuttingDown() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.shuttingDown
}

var Shutdown = &ShutdownState{}
