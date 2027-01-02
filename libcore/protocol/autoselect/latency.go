package autoselect

import (
	"context"
	"errors"
	"sync"
	"time"

	"github.com/sagernet/sing-box/adapter"
)

// The ticker can fire while a slow full check is still running. Recheck the
// deadline after taking the lock rather than queuing a second optimization.
func (p *prober) runScheduledLatencyCheck(ctx context.Context) {
	p.probeMu.Lock()
	defer p.probeMu.Unlock()
	p.mu.Lock()
	due := !p.closed && !p.now().Before(p.nextCheckAt)
	p.mu.Unlock()
	if due && ctx.Err() == nil {
		p.runProbeBatchLocked(ctx, p.allTargets(), time.Time{}, probeBatchOptions{deferOptimizationIfBusy: true})
	}
}

func (r probeOutcome) ok() bool { return r.err == nil && r.delay > 0 }

// Bound both the initial fan-out and the number of simultaneous retries.
func (p *prober) latencyProbe(ctx context.Context, tag string) probeOutcome {
	delay, err := p.probeFn(ctx, tag)
	return probeOutcome{tag: tag, delay: delay, err: err}
}

func (p *prober) latencyProbeWithLimit(ctx context.Context, tag string, maxTimeout time.Duration) probeOutcome {
	if maxTimeout > 0 {
		attemptCtx, cancel := context.WithTimeout(ctx, maxTimeout)
		defer cancel()
		delay, err := p.probeFn(attemptCtx, tag)
		return probeOutcome{tag: tag, delay: delay, err: err}
	}
	return p.latencyProbe(ctx, tag)
}

func (p *prober) probeLatencySet(ctx context.Context, tags []string, workers int, confirmTag string, maxTimeout time.Duration, accept func(probeOutcome)) {
	workers = max(1, workers)
	queue := make(chan string, len(tags))
	for _, tag := range tags {
		queue <- tag
	}
	close(queue)
	results := make(chan probeOutcome, workers)
	var wg sync.WaitGroup
	for range min(workers, len(tags)) {
		wg.Go(func() {
			for tag := range queue {
				if ctx.Err() != nil {
					return
				}
				out := p.latencyProbeWithLimit(ctx, tag, maxTimeout)
				if tag == confirmTag && !out.ok() && ctx.Err() == nil {
					// Verify the active member immediately, not behind a queue of slow backups.
					out = p.latencyProbeWithLimit(ctx, tag, maxTimeout)
				}
				if ctx.Err() != nil && (errors.Is(out.err, context.Canceled) || errors.Is(out.err, context.DeadlineExceeded)) {
					return
				}
				results <- out
			}
		})
	}
	go func() {
		wg.Wait()
		close(results)
	}()
	for out := range results {
		accept(out)
	}
}

// No cached member, stale URLTest result or passive response time can win
// an early promotion. A pin made while the probe was running takes priority.
func (s *scorer) acceptReady(out probeOutcome, original string, failed bool, now time.Time) (bool, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.members[out.tag] == nil || s.pinnedTag != "" || s.activeTag != original {
		return false, false
	}
	reason := "best available"
	if failed {
		reason = "failover"
		if st := s.members[original]; st != nil && s.recentResponseLocked(st, now) {
			return false, false
		}
	} else if st := s.members[original]; st != nil && st.available && (st.lastDelay > 0 || !st.lastResponseAt.IsZero()) {
		return false, false
	}
	s.recordSampleLocked(out.tag, out.delay, nil, now)
	s.setActiveLocked(out.tag, reason, now)
	return true, out.tag != original
}

func (s *scorer) recentResponseLocked(st *memberState, now time.Time) bool {
	// A socket opening or an unanswered write alone is not a response.
	return !st.lastResponseAt.IsZero() && (now.Sub(st.lastResponseAt) <= liveDataStallExempt ||
		(s.liveData != nil && s.liveData(st.tag, now, liveDataStallExempt)))
}

func (p *prober) runLatencyRound(ctx context.Context, tags []string, now time.Time, active string, opts probeBatchOptions) map[string]uint16 {
	outcomes := make(map[string]probeOutcome, len(tags))
	delays := make(map[string]uint16, len(tags))
	early := ""
	failedOver := false
	cold := !p.scorer.isCurrentActiveHealthy()
	best := ""
	record := func(r probeOutcome) {
		outcomes[r.tag] = r
		if r.ok() {
			delays[r.tag] = r.delay
			if best == "" || r.delay < delays[best] {
				best = r.tag
			}
		}
	}
	// Only actual failure of the current carrier can interrupt an ongoing
	// round. In particular, a faster intermediate result cannot do so.
	offer := func(failed bool) {
		if early != "" || best == "" || ctx.Err() != nil || p.isClosed() {
			return
		}
		accepted, switched := p.scorer.acceptReady(outcomes[best], active, failed, p.now())
		if accepted {
			early, failedOver = best, failed
			if switched && p.onSwitchFn != nil {
				p.onSwitchFn()
			}
		}
	}

	workers := p.effectiveConcurrency()
	if opts.verifyOnly {
		r := p.latencyProbe(ctx, active)
		if !r.ok() && ctx.Err() == nil {
			r = p.latencyProbe(ctx, active)
		}
		if ctx.Err() != nil || p.isClosed() {
			return nil
		}
		record(r)
		if !r.ok() && p.scorer.pinned() == "" && !p.scorer.hasRecentResponse(active, p.now()) {
			others := make([]string, 0, len(tags))
			for _, tag := range tags {
				if tag != active {
					others = append(others, tag)
				}
			}
			// Give concurrent replies a short chance to compete, without
			// waiting on dead backups or starting another optimization.
			backupCtx, cancel := context.WithCancel(ctx)
			defer cancel()
			var timer *time.Timer
			p.probeLatencySet(backupCtx, others, workers, "", 0, func(out probeOutcome) {
				record(out)
				if out.ok() && timer == nil {
					timer = time.AfterFunc(40*time.Millisecond, cancel)
				}
			})
			if timer != nil {
				timer.Stop()
			}
		}
	} else {
		var retry []string
		activeFailed := false
		p.probeLatencySet(ctx, tags, workers, active, 0, func(r probeOutcome) {
			record(r)
			if !r.ok() {
				if r.tag == active {
					activeFailed = true
				} else if p.scorer == nil || p.scorer.shouldRetryFailedMember(r.tag) {
					retry = append(retry, r.tag)
				}
			}
			if cold || activeFailed {
				offer(activeFailed)
			}
		})
		if len(retry) > 0 && ctx.Err() == nil && (len(delays) > 0 || p.connectivityCheckFn == nil || p.connectivityCheckFn(ctx)) {
			retryWorkers := min(workers, max(4, workers/2))
			retryTimeout := min(p.effectiveProbeTimeout(), 2500*time.Millisecond)
			p.probeLatencySet(ctx, retry, retryWorkers, "", retryTimeout, func(r probeOutcome) {
				record(r)
				if cold || activeFailed {
					offer(activeFailed)
				}
			})
		}
	}
	if p.isClosed() || len(outcomes) == 0 || (ctx.Err() != nil && !errors.Is(ctx.Err(), context.DeadlineExceeded)) {
		return nil
	}
	if now.IsZero() {
		now = p.now()
	}
	offline := len(delays) == 0 && p.connectivityCheckFn != nil && !p.connectivityCheckFn(ctx)
	p.localOffline.Store(offline)
	if !opts.verifyOnly {
		p.mu.Lock()
		if !offline {
			p.lastCheckAt = now
		}
		p.resetCheckScheduleLocked(now)
		p.mu.Unlock()
	}
	if offline {
		return delays
	}
	hold := opts.verifyOnly || failedOver || (opts.deferOptimizationIfBusy && p.isBulkTransferActiveFn != nil && p.isBulkTransferActiveFn(active, now))
	switched := p.scorer.commitLatency(outcomes, early, now, opts.verifyOnly, hold)
	for _, out := range outcomes {
		if out.ok() && p.onProbeSuccessFn != nil {
			p.onProbeSuccessFn(out.tag)
		}
		if p.history != nil {
			if out.ok() {
				p.history.StoreURLTestHistory(out.tag, &adapter.URLTestHistory{Time: now, Delay: out.delay})
			} else {
				p.history.DeleteURLTestHistory(out.tag)
			}
		}
	}
	if p.history != nil {
		p.history.NotifyUpdated()
	}
	if switched && p.onSwitchFn != nil {
		p.onSwitchFn()
	}
	if p.onPersistFn != nil && (!opts.verifyOnly || switched) {
		p.onPersistFn()
	}
	return delays
}

func (s *scorer) hasRecentResponse(tag string, now time.Time) bool {
	s.mu.RLock()
	defer s.mu.RUnlock()
	st := s.members[tag]
	return st != nil && s.recentResponseLocked(st, now)
}

// Publish the results and make one tolerance decision from this round only.
// A partial/cancelled round may refresh samples but cannot overwrite the
// restart winner or evict a carrier that wasn't verified in this round.
func (s *scorer) commitLatency(results map[string]probeOutcome, early string, now time.Time, verifyOnly, hold bool) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	items := make([]scoredEntryRef, 0, len(results))
	var current *scoredEntryRef
	fastest := ""
	for _, tag := range s.order {
		r, ok := results[tag]
		if !ok {
			continue
		}
		st := s.members[tag]
		if tag != early {
			if !r.ok() && s.recentResponseLocked(st, now) {
				// Preserve verified service without inventing a measurement.
				st.lastDelay = 0
				st.available = true
				st.lastError = ""
			} else {
				s.recordSampleLocked(tag, r.delay, r.err, now)
			}
		}
		item := scoredEntryRef{st: st, delay: r.delay, available: r.ok()}
		if r.ok() {
			items = append(items, item)
			if fastest == "" || r.delay < results[fastest].delay {
				fastest = tag
			}
		}
		if tag == s.activeTag {
			current = &item
		}
	}
	if !verifyOnly && len(results) == len(s.order) {
		s.fastestTag = fastest
	}
	if s.pinnedTag != "" || len(items) == 0 || (s.activeTag != "" && current == nil) {
		return false
	}
	if current != nil {
		if current.available && (hold || len(results) != len(s.order)) {
			return false
		}
		if !current.available && current.st.available {
			return false
		}
	}
	_, _, switched, _ := s.evaluateLatencyLocked(now, items, current)
	return switched
}
