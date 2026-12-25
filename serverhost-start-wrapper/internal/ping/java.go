package ping

import (
	"bytes"
	"context"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"time"
)

func (sp *ServerPinger) pingJava(ctx context.Context, address *net.TCPAddr) (*StatusResponse, error) {
	ctx, cancel := context.WithTimeout(ctx, ConnectTimeout)
	defer cancel()

	var d net.Dialer
	conn, err := d.DialContext(ctx, "tcp", address.String())
	if err != nil {
		return nil, err
	}
	defer conn.Close()

	conn.SetReadDeadline(time.Now().Add(ReadTimeout))

	handshake := new(bytes.Buffer)
	writeVarInt(handshake, 0x00)
	writeVarInt(handshake, 4)
	writeVarInt(handshake, len(address.IP.String()))
	handshake.WriteString(address.IP.String())
	binary.Write(handshake, binary.BigEndian, uint16(address.Port))
	writeVarInt(handshake, 1)

	handshakePacket := new(bytes.Buffer)
	writeVarInt(handshakePacket, handshake.Len())
	handshake.WriteTo(handshakePacket)
	_, err = conn.Write(handshakePacket.Bytes())
	if err != nil {
		return nil, err
	}

	_, err = conn.Write([]byte{0x01, 0x00})
	if err != nil {
		return nil, err
	}

	jsonStr, err := fetchJSON(conn)
	if err != nil {
		return nil, err
	}

	return parseJSONResponse(jsonStr)
}

func (sp *ServerPinger) pingJavaWithProxyProtocol(ctx context.Context, address *net.TCPAddr) (*StatusResponse, error) {
	ctx, cancel := context.WithTimeout(ctx, ConnectTimeout)
	defer cancel()

	var d net.Dialer
	conn, err := d.DialContext(ctx, "tcp", address.String())
	if err != nil {
		return nil, err
	}
	defer conn.Close()

	conn.SetReadDeadline(time.Now().Add(ReadTimeout))

	proxyHeader := fmt.Sprintf("PROXY TCP4 127.0.0.1 %s 12345 %d\r\n", address.IP.String(), address.Port)
	_, err = conn.Write([]byte(proxyHeader))
	if err != nil {
		return nil, err
	}

	handshake := new(bytes.Buffer)
	writeVarInt(handshake, 0x00)
	writeVarInt(handshake, 4)
	writeVarInt(handshake, len(address.IP.String()))
	handshake.WriteString(address.IP.String())
	binary.Write(handshake, binary.BigEndian, uint16(address.Port))
	writeVarInt(handshake, 1)

	handshakePacket := new(bytes.Buffer)
	writeVarInt(handshakePacket, handshake.Len())
	handshake.WriteTo(handshakePacket)
	_, err = conn.Write(handshakePacket.Bytes())
	if err != nil {
		return nil, err
	}

	_, err = conn.Write([]byte{0x01, 0x00})
	if err != nil {
		return nil, err
	}

	jsonStr, err := fetchJSON(conn)
	if err != nil {
		return nil, err
	}

	return parseJSONResponse(jsonStr)
}

func fetchJSON(conn net.Conn) (string, error) {
	_, err := readVarInt(conn)
	if err != nil {
		return "", err
	}

	id, err := readVarInt(conn)
	if err != nil {
		return "", err
	}

	if id != 0x00 {
		return "", fmt.Errorf("invalid packet ID: %d", id)
	}

	length, err := readVarInt(conn)
	if err != nil {
		return "", err
	}

	if length <= 0 {
		return "", errors.New("invalid string length")
	}

	jsonBytes := make([]byte, length)
	_, err = io.ReadFull(conn, jsonBytes)
	if err != nil {
		return "", err
	}

	return string(jsonBytes), nil
}

func parseJSONResponse(jsonStr string) (*StatusResponse, error) {
	var response StatusResponse
	err := json.Unmarshal([]byte(jsonStr), &response)
	if err != nil {
		return nil, fmt.Errorf("error parsing JSON: %w", err)
	}

	response.ServerType = ServerTypeJava
	return &response, nil
}

func readVarInt(r io.Reader) (int, error) {
	var result int
	var numRead int

	for {
		var b [1]byte
		_, err := r.Read(b[:])
		if err != nil {
			return 0, err
		}

		value := int(b[0] & 0x7F)
		result |= value << (7 * numRead)

		numRead++
		if numRead > 5 {
			return 0, errors.New("VarInt too big")
		}

		if b[0]&0x80 == 0 {
			break
		}
	}

	return result, nil
}

func writeVarInt(w io.Writer, value int) {
	for {
		temp := byte(value & 0x7F)
		value >>= 7
		if value != 0 {
			temp |= 0x80
		}
		w.Write([]byte{temp})
		if value == 0 {
			break
		}
	}
}
