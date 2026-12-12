package libcore

import "libcore/protocol/amneziawg"

// AmneziaWGInstance is a loopback SOCKS adapter managed by OwnBox.
type AmneziaWGInstance struct {
	bridge *amneziawg.Bridge
}

func StartAmneziaWG(config string, port int32, password string, prepare bool) (*AmneziaWGInstance, error) {
	bridge, err := amneziawg.Start(config, int(port), password, prepare)
	if err != nil {
		return nil, err
	}
	return &AmneziaWGInstance{bridge: bridge}, nil
}

func (i *AmneziaWGInstance) Close() error {
	return i.bridge.Close()
}

func (i *AmneziaWGInstance) PollHandshake() string {
	return i.bridge.PollHandshake()
}
