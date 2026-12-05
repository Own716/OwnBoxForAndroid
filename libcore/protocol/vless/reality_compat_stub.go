//go:build !with_utls

package vless

import (
	"context"
	"errors"

	sbTLS "github.com/sagernet/sing-box/common/tls"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common/logger"
	N "github.com/sagernet/sing/common/network"
	aTLS "github.com/sagernet/sing/common/tls"
)

func newCompactRealityConfig(_ context.Context, _ string, _ option.OutboundTLSOptions) (aTLS.Config, error) {
	return nil, nil
}

func shouldFallbackRealityError(err error) bool {
	if err == nil {
		return false
	}
	return !errors.Is(err, context.Canceled) && !errors.Is(err, context.DeadlineExceeded)
}

func newAdaptiveRealityDialer(
	dialer N.Dialer,
	pqConfig aTLS.Config,
	_ aTLS.Config,
	_ *bool,
	_ logger.ContextLogger,
) sbTLS.Dialer {
	return sbTLS.NewDialer(dialer, pqConfig)
}
