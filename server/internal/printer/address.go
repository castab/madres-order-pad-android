package printer

import (
	"errors"
	"fmt"
	"net"
	"net/url"
	"strconv"
	"strings"
)

// Address completes a network printer's address that someone typed, or says that
// it can't be one.
func Address(typed string) (string, error) {
	bad := errors.New("That isn't an IP address or a hostname, such as 192.168.1.50.")
	typed = strings.TrimSpace(typed)
	host, port, err := net.SplitHostPort(typed)
	if err != nil {
		host, port = strings.Trim(typed, "[]"), "9100"
	}
	if n, err := strconv.Atoi(port); err != nil || n < 1 || n > 65535 {
		return "", bad
	}
	if net.ParseIP(host) == nil {
		u, err := url.Parse(fmt.Sprintf("http://%s/", host))
		if err != nil || host == "" || u.Host != host || strings.ContainsAny(host, ":@ ") {
			return "", bad
		}
	}
	return net.JoinHostPort(host, port), nil
}
