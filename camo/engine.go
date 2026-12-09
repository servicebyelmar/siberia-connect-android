package main

import (
	"sync"
	"time"
)

// Engine — port of camo_vpn/morph.py: watches tunnel health and rotates the transport wrapper on DPI signals
// (handshake resets/timeouts = blocking, sudden RTT jumps on working connections = throttling).
type Engine struct {
	mu         sync.Mutex
	transports []string
	i          int
	events     []bool // last `window` results of the CURRENT transport; true = healthy
	window     int
	streak     int
	failRatio  float64
	rttFactor  float64
	baseline   map[string]float64 // EMA of healthy RTT per transport
	OnSwitch   func(from, to string)
}

func NewEngine(transports []string) *Engine {
	return &Engine{transports: transports, window: 8, streak: 2, failRatio: 0.5, rttFactor: 4.0, baseline: map[string]float64{}}
}

func (e *Engine) Current() string {
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.transports[e.i]
}

// Order: current transport first, then the fallbacks.
func (e *Engine) Order() []string {
	e.mu.Lock()
	defer e.mu.Unlock()
	return append(append([]string{}, e.transports[e.i:]...), e.transports[:e.i]...)
}

// Report a result; rtt < 0 = unknown.
func (e *Engine) Report(transport string, ok bool, rtt float64) {
	e.mu.Lock()
	var from, to string
	if base, has := e.baseline[transport]; ok && rtt >= 0 {
		if has && rtt > base*e.rttFactor {
			ok = false // throttled: works, but suspiciously slow
		} else if has {
			e.baseline[transport] = base*0.8 + rtt*0.2
		} else {
			e.baseline[transport] = rtt
		}
	}
	if transport != e.transports[e.i] {
		e.mu.Unlock()
		return // fallback attempts do not judge the active wrapper
	}
	e.events = append(e.events, ok)
	if len(e.events) > e.window {
		e.events = e.events[len(e.events)-e.window:]
	}
	if e.suspicious() {
		from = e.transports[e.i]
		e.i = (e.i + 1) % len(e.transports)
		e.events = nil
		to = e.transports[e.i]
	}
	cb := e.OnSwitch
	e.mu.Unlock()
	if from != "" {
		logf("DPI suspected, switching %s -> %s", from, to)
		if cb != nil {
			cb(from, to)
		}
	}
}

func (e *Engine) suspicious() bool {
	n := len(e.events)
	if n >= e.streak {
		allBad := true
		for _, ok := range e.events[n-e.streak:] {
			allBad = allBad && !ok
		}
		if allBad {
			return true
		}
	}
	if n >= 4 {
		bad := 0
		for _, ok := range e.events {
			if !ok {
				bad++
			}
		}
		return float64(bad)/float64(n) >= e.failRatio
	}
	return false
}

// Watch: background probe of the current transport every interval (like morph.watch).
func (e *Engine) Watch(probe func(string) error, interval time.Duration, stop <-chan struct{}) {
	for {
		t, t0 := e.Current(), time.Now()
		if err := probe(t); err != nil {
			logf("probe %s failed: %v", t, err)
			e.Report(t, false, -1)
		} else {
			e.Report(t, true, time.Since(t0).Seconds())
		}
		select {
		case <-stop:
			return
		case <-time.After(interval):
		}
	}
}
