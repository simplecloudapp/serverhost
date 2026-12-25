package ping

import (
	"encoding/json"
	"time"
)

type ServerType int

const (
	ServerTypeJava ServerType = iota
	ServerTypeBedrock
)

func (s ServerType) String() string {
	switch s {
	case ServerTypeJava:
		return "JAVA"
	case ServerTypeBedrock:
		return "BEDROCK"
	default:
		return "UNKNOWN"
	}
}

type StatusResponse struct {
	Description Description `json:"description"`
	Players     Players     `json:"players"`
	Version     *Version    `json:"version,omitempty"`
	Favicon     string      `json:"favicon,omitempty"`
	Time        int         `json:"time,omitempty"`
	ServerType  ServerType  `json:"-"`
}

type Description struct {
	Text string `json:"text,omitempty"`
}

func (d *Description) UnmarshalJSON(data []byte) error {
	var objMap map[string]interface{}
	err := json.Unmarshal(data, &objMap)
	if err == nil {
		if text, ok := objMap["text"].(string); ok {
			d.Text = text
			return nil
		}
	}

	var text string
	err = json.Unmarshal(data, &text)
	if err != nil {
		return err
	}
	d.Text = text
	return nil
}

type Players struct {
	Max    int      `json:"max"`
	Online int      `json:"online"`
	Sample []Player `json:"sample,omitempty"`
}

type Player struct {
	Name string `json:"name"`
	ID   string `json:"id"`
}

type Version struct {
	Name     string `json:"name,omitempty"`
	Protocol int    `json:"protocol,omitempty"`
}

type CachedMethod struct {
	MethodIndex int
	Timestamp   time.Time
}

const (
	ConnectTimeout        = 2 * time.Second
	ReadTimeout           = 2 * time.Second
	CacheRevalidationTime = 10 * time.Minute
)
