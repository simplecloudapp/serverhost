package ping

import (
	"context"
	"fmt"
	"net"
	"sync"
	"time"
)

type pingMethod struct {
	Name         string
	PingFunction func(context.Context, *net.TCPAddr) (*StatusResponse, error)
	ServerType   ServerType
}

type ServerPinger struct {
	serverMethodCache sync.Map
	pingMethods       []pingMethod
}

func NewServerPinger() *ServerPinger {
	sp := &ServerPinger{}

	sp.pingMethods = []pingMethod{
		{"Standard Java", sp.pingJava, ServerTypeJava},
		{"Java with PROXY Protocol", sp.pingJavaWithProxyProtocol, ServerTypeJava},
		{"Standard Bedrock", sp.pingBedrock, ServerTypeBedrock},
		{"Bedrock with PROXY Protocol", sp.pingBedrockWithProxyProtocol, ServerTypeBedrock},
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
