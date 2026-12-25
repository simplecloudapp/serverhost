package ping

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"strconv"
	"time"
)

const (
	BedrockMagic                = "00ffff00fefefefefdfdfdfd12345678"
	BedrockUnconnectedPing byte = 0x01
	BedrockUnconnectedPong byte = 0x1C
)

func (sp *ServerPinger) pingBedrock(ctx context.Context, address *net.TCPAddr) (*StatusResponse, error) {
	ctx, cancel := context.WithTimeout(ctx, ConnectTimeout)
	defer cancel()

	udpAddr := &net.UDPAddr{
		IP:   address.IP,
		Port: address.Port,
	}
	conn, err := net.DialUDP("udp", nil, udpAddr)
	if err != nil {
		return nil, err
	}
	defer conn.Close()

	conn.SetReadDeadline(time.Now().Add(ReadTimeout))

	pingPacket := createBedrockPingPacket()
	_, err = conn.Write(pingPacket)
	if err != nil {
		return nil, err
	}

	buffer := make([]byte, 1024)
	n, _, err := conn.ReadFromUDP(buffer)
	if err != nil {
		return nil, err
	}

	return parseBedrockResponse(buffer[:n])
}

func (sp *ServerPinger) pingBedrockWithProxyProtocol(ctx context.Context, address *net.TCPAddr) (*StatusResponse, error) {
	ctx, cancel := context.WithTimeout(ctx, ConnectTimeout)
	defer cancel()

	var d net.Dialer
	conn, err := d.DialContext(ctx, "tcp", address.String())
	if err != nil {
		return nil, err
	}
	defer conn.Close()

	conn.SetReadDeadline(time.Now().Add(ReadTimeout))

	proxyHeader := fmt.Sprintf("PROXY UDP4 127.0.0.1 %s 12345 %d\r\n", address.IP.String(), address.Port)
	_, err = conn.Write([]byte(proxyHeader))
	if err != nil {
		return nil, err
	}

	pingPacket := createBedrockPingPacket()
	_, err = conn.Write(pingPacket)
	if err != nil {
		return nil, err
	}

	buffer := make([]byte, 1024)
	n, err := conn.Read(buffer)
	if err != nil {
		return nil, err
	}

	return parseBedrockResponse(buffer[:n])
}

func createBedrockPingPacket() []byte {
	buf := new(bytes.Buffer)
	buf.WriteByte(BedrockUnconnectedPing)
	binary.Write(buf, binary.BigEndian, time.Now().UnixNano()/int64(time.Millisecond))
	magicBytes := hexStringToBytes(BedrockMagic)
	buf.Write(magicBytes)
	binary.Write(buf, binary.BigEndian, int64(2))
	return buf.Bytes()
}

func parseBedrockResponse(data []byte) (*StatusResponse, error) {
	if len(data) < 35 {
		return nil, errors.New("invalid Bedrock response: too short")
	}

	reader := bytes.NewReader(data)

	var packetID byte
	err := binary.Read(reader, binary.BigEndian, &packetID)
	if err != nil {
		return nil, err
	}

	if packetID != BedrockUnconnectedPong {
		return nil, fmt.Errorf("invalid Bedrock response packet ID: %d", packetID)
	}

	var timestamp int64
	err = binary.Read(reader, binary.BigEndian, &timestamp)
	if err != nil {
		return nil, err
	}

	var serverGUID int64
	err = binary.Read(reader, binary.BigEndian, &serverGUID)
	if err != nil {
		return nil, err
	}

	_, err = reader.Seek(16, io.SeekCurrent)
	if err != nil {
		return nil, err
	}

	serverInfoBytes := make([]byte, reader.Len())
	_, err = reader.Read(serverInfoBytes)
	if err != nil {
		return nil, err
	}

	serverInfo := string(serverInfoBytes)
	parts := bytes.Split(serverInfoBytes, []byte{';'})

	if len(parts) < 6 {
		return nil, fmt.Errorf("invalid Bedrock server info format: %s", serverInfo)
	}

	online, err := parseInt(string(parts[4]))
	if err != nil {
		online = 0
	}

	max, err := parseInt(string(parts[5]))
	if err != nil {
		max = 0
	}

	protocol, err := parseInt(string(parts[2]))
	if err != nil {
		protocol = 0
	}

	return &StatusResponse{
		Description: Description{
			Text: fmt.Sprintf("%s [Bedrock]", string(parts[1])),
		},
		Players: Players{
			Max:    max,
			Online: online,
		},
		Version: &Version{
			Name:     fmt.Sprintf("%s %s", string(parts[0]), string(parts[3])),
			Protocol: protocol,
		},
		Favicon:    "",
		Time:       0,
		ServerType: ServerTypeBedrock,
	}, nil
}

func hexStringToBytes(hex string) []byte {
	if len(hex)%2 != 0 {
		return nil
	}

	result := make([]byte, len(hex)/2)
	for i := 0; i < len(hex); i += 2 {
		b, err := parseInt(hex[i:i+2], 16)
		if err != nil {
			return nil
		}
		result[i/2] = byte(b)
	}
	return result
}

func parseInt(s string, base ...int) (int, error) {
	if s == "" {
		return 0, errors.New("empty string")
	}

	b := 10
	if len(base) > 0 {
		b = base[0]
	}

	v, err := strconv.ParseInt(s, b, 64)
	return int(v), err
}
