package protocol

import (
	"bytes"
	"net"

	"libcore/protocol/shadowsocksr/pool"
)

type Conn struct {
	net.Conn
	Protocol
	decoded      bytes.Buffer
	underDecoded bytes.Buffer
}

func (c *Conn) Read(b []byte) (int, error) {
	if len(b) == 0 {
		return 0, nil
	}
	if c.decoded.Len() > 0 {
		return c.decoded.Read(b)
	}

	buf := pool.Get(pool.RelayBufferSize)
	defer pool.Put(buf)
	for c.decoded.Len() == 0 {
		n, err := c.Conn.Read(buf)
		if n > 0 {
			c.underDecoded.Write(buf[:n])
			if decErr := c.Decode(&c.decoded, &c.underDecoded); decErr != nil {
				return 0, decErr
			}
		}
		if err != nil {
			if c.decoded.Len() > 0 {
				break
			}
			return 0, err
		}
	}
	n, _ := c.decoded.Read(b)
	return n, nil
}

func (c *Conn) Write(b []byte) (int, error) {
	bLength := len(b)
	buf := pool.GetBuffer()
	defer pool.PutBuffer(buf)
	err := c.Encode(buf, b)
	if err != nil {
		return 0, err
	}
	_, err = c.Conn.Write(buf.Bytes())
	if err != nil {
		return 0, err
	}
	return bLength, nil
}
