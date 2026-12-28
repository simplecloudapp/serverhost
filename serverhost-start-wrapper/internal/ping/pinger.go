package ping

import (
	"context"
	"errors"
	"fmt"
	"net"
	"sync"
	"syscall"
	"time"
)

type pingMethod struct {
	Name             string
	PingFunction     func(context.Context, *net.TCPAddr) (*StatusResponse, error)
	ServerType       ServerType
	SendsProxyHeader bool
}

type ServerPinger struct {
	serverMethodCache sync.Map
	pingMethods       []pingMethod
}

// Result is the outcome of one ping: a Response, or the Err that kept it from getting one.
type Result struct {
	Response *StatusResponse
	Latency  time.Duration
	Err      error
}

func NewServerPinger() *ServerPinger {
	sp := &ServerPinger{}

	sp.pingMethods = []pingMethod{
		{"Standard Java", sp.pingJava, ServerTypeJava, false},
		{"Java with PROXY Protocol", sp.pingJavaWithProxyProtocol, ServerTypeJava, true},
		{"Standard Bedrock", sp.pingBedrock, ServerTypeBedrock, false},
		{"Bedrock with PROXY Protocol", sp.pingBedrockWithProxyProtocol, ServerTypeBedrock, true},
	}

	return sp
}

func (sp *ServerPinger) Ping(ctx context.Context, address string) (*StatusResponse, error) {
	tcpAddr, err := net.ResolveTCPAddr("tcp", address)
	if err != nil {
		return nil, fmt.Errorf("failed to resolve address: %w", err)
	}

	serverKey := address
	currentTime := time.Now()

	var cachedMethod CachedMethod
	var hasCachedMethod bool
	if val, ok := sp.serverMethodCache.Load(serverKey); ok {
		cachedMethod = val.(CachedMethod)
		hasCachedMethod = true
	}

	if hasCachedMethod && currentTime.Sub(cachedMethod.Timestamp) < CacheRevalidationTime {
		method := sp.pingMethods[cachedMethod.MethodIndex]
		response, err := method.PingFunction(ctx, tcpAddr)
		if err == nil && response != nil {
			sp.serverMethodCache.Store(serverKey, CachedMethod{
				MethodIndex: cachedMethod.MethodIndex,
				Timestamp:   currentTime,
			})
			response.ServerType = method.ServerType
			return response, nil
		}
	}

	var lastErr error

	for i, method := range sp.pingMethods {
		if hasCachedMethod && i == cachedMethod.MethodIndex &&
			currentTime.Sub(cachedMethod.Timestamp) < CacheRevalidationTime {
			continue
		}

		response, err := method.PingFunction(ctx, tcpAddr)
		if err == nil && response != nil {
			sp.serverMethodCache.Store(serverKey, CachedMethod{
				MethodIndex: i,
				Timestamp:   currentTime,
			})
			response.ServerType = method.ServerType
			return response, nil
		}
		lastErr = err
	}

	if lastErr != nil {
		return nil, fmt.Errorf("failed to ping server %s (all methods failed): %w", serverKey, lastErr)
	}
	return nil, fmt.Errorf("failed to ping server %s (all methods failed)", serverKey)
}

// plainPingHeadStart is how long a plain ping may take before the methods with a PROXY header ping too.
const plainPingHeadStart = 300 * time.Millisecond

// PingUntilDone pings until ctx is done and sends every result. Each method pings on its own, so one that the server
// leaves unanswered doesn't hold up the others. The results don't affect which method Ping uses.
//
// The plain methods pause for retryDelay between their pings. The methods with a PROXY header ping only when the server
// leaves a plain ping unanswered. Each opens another connection, and BungeeCord accepts only a few per address
// (connection_throttle_limit), so they could use up those that the plain ping needs.
func (sp *ServerPinger) PingUntilDone(ctx context.Context, address string, retryDelay time.Duration) <-chan Result {
	results := make(chan Result)
	var proxyHeaderTriggers []chan struct{}
	for _, method := range sp.pingMethods {
		if method.SendsProxyHeader {
			trigger := make(chan struct{})
			proxyHeaderTriggers = append(proxyHeaderTriggers, trigger)
			go method.pingWhenTriggered(ctx, address, trigger, results)
		}
	}
	triggerProxyHeaderPings := func() {
		for _, trigger := range proxyHeaderTriggers {
			select {
			case trigger <- struct{}{}:
			default: // still busy with its last ping
			}
		}
	}
	for _, method := range sp.pingMethods {
		if !method.SendsProxyHeader {
			go method.pingRepeatedly(ctx, address, retryDelay, results, triggerProxyHeaderPings)
		}
	}
	return results
}

// pingRepeatedly calls onUnanswered when a ping takes longer than plainPingHeadStart, and when one fails other than by a
// refused connection.
func (method pingMethod) pingRepeatedly(ctx context.Context, address string, retryDelay time.Duration, results chan<- Result, onUnanswered func()) {
	for {
		headStart := time.AfterFunc(plainPingHeadStart, onUnanswered)
		result := method.ping(ctx, address)
		headStart.Stop()
		if result.Err != nil && !errors.Is(result.Err, syscall.ECONNREFUSED) {
			onUnanswered()
		}

		select {
		case results <- result:
		case <-ctx.Done():
			return
		}

		select {
		case <-time.After(retryDelay):
		case <-ctx.Done():
			return
		}
	}
}

func (method pingMethod) pingWhenTriggered(ctx context.Context, address string, trigger <-chan struct{}, results chan<- Result) {
	for {
		select {
		case <-trigger:
		case <-ctx.Done():
			return
		}

		result := method.ping(ctx, address)
		select {
		case results <- result:
		case <-ctx.Done():
			return
		}
	}
}

func (method pingMethod) ping(ctx context.Context, address string) Result {
	tcpAddr, err := net.ResolveTCPAddr("tcp", address)
	if err != nil {
		return Result{Err: fmt.Errorf("failed to resolve address: %w", err)}
	}

	startTime := time.Now()
	response, err := method.PingFunction(ctx, tcpAddr)
	if err != nil {
		return Result{Err: fmt.Errorf("%s: %w", method.Name, err)}
	}
	response.ServerType = method.ServerType
	return Result{Response: response, Latency: time.Since(startTime)}
}
