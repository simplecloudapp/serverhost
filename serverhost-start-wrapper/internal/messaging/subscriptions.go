package messaging

import (
	"sync"

	"github.com/nats-io/nats.go"
)

type SubscriptionManager struct {
	mu   sync.Mutex
	subs []*nats.Subscription
}

func (sm *SubscriptionManager) Add(newSubs []*nats.Subscription) {
	sm.mu.Lock()
	defer sm.mu.Unlock()
	sm.subs = append(sm.subs, newSubs...)
}

func (sm *SubscriptionManager) Cleanup() {
	sm.mu.Lock()
	defer sm.mu.Unlock()

	for _, sub := range sm.subs {
		if sub != nil {
			if err := sub.Unsubscribe(); err != nil {
				StderrPrintf("Failed to unsubscribe: %v", err)
			}
		}
	}
	sm.subs = sm.subs[:0]
}

var Subscriptions = &SubscriptionManager{}
