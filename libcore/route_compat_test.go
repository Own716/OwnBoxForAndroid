package libcore

import "testing"

// Exercise the same registries used by Android when validating custom rules.
func TestRouteOnlyAndProtocolSniffers(t *testing.T) {
	instance, err := checkConfig(`{
		"http_clients":[
			{"tag":"h2","version":2,"connection_rotation_interval":"10m"},
			{"tag":"h3","version":3,"connection_rotation_interval":"30m"}
		],
		"outbounds":[{"type":"direct","tag":"direct"}],
		"route":{"rules":[
			{"network":"udp","action":"sniff","sniffer":["wireguard","tailscale-disco"]},
			{"protocol":["wireguard","tailscale-disco"],"action":"route","outbound":"direct"},
			{"domain_suffix":["example.org"],"action":"resolve","route_only":true}
		]}
	}`)
	if err != nil {
		t.Fatal(err)
	}
	if err = instance.Close(); err != nil {
		t.Fatal(err)
	}
}
