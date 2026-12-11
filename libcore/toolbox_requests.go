package libcore

import (
	"context"
	"sync"
	"time"

	"github.com/gofrs/uuid/v5"
)

type toolboxRequest struct {
	cancel context.CancelFunc
}

var (
	toolboxRequestsMu sync.Mutex
	toolboxRequests   = make(map[string]*toolboxRequest)
)

// CancelToolboxRequest stops only the matching auxiliary request, never the VPN
// or the speed test. Keep a short marker if IPC delivered cancellation first.
func CancelToolboxRequest(id string) {
	if _, err := uuid.FromString(id); err != nil {
		return
	}
	toolboxRequestsMu.Lock()
	defer toolboxRequestsMu.Unlock()
	if request := toolboxRequests[id]; request != nil {
		if request.cancel != nil {
			request.cancel()
		}
		return
	}
	if len(toolboxRequests) >= 128 {
		return
	}
	marker := &toolboxRequest{}
	toolboxRequests[id] = marker
	time.AfterFunc(20*time.Second, func() {
		toolboxRequestsMu.Lock()
		defer toolboxRequestsMu.Unlock()
		if toolboxRequests[id] == marker {
			delete(toolboxRequests, id)
		}
	})
}

func beginToolboxRequest(id string, timeout time.Duration) (context.Context, func()) {
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	if _, err := uuid.FromString(id); err != nil {
		return ctx, cancel
	}
	toolboxRequestsMu.Lock()
	defer toolboxRequestsMu.Unlock()
	if toolboxRequests[id] != nil || len(toolboxRequests) >= 128 {
		cancel()
		return ctx, cancel
	}
	request := &toolboxRequest{cancel: cancel}
	toolboxRequests[id] = request
	return ctx, func() {
		cancel()
		toolboxRequestsMu.Lock()
		defer toolboxRequestsMu.Unlock()
		if toolboxRequests[id] == request {
			delete(toolboxRequests, id)
		}
	}
}
