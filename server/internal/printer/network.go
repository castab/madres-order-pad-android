package printer

import (
	"net"

	"orderpad/internal/ticket"
)

// Network is a raw ESC/POS printer on TCP port 9100. It connects for each
// status check or job and closes afterwards.
type Network struct {
	Address string
	Timing  Timing
}

// NewNetwork returns a printer at host:port.
func NewNetwork(address string) *Network { return &Network{Address: address, Timing: DefaultTiming} }

// Kind is always KindNetwork.
func (n *Network) Kind() Kind { return KindNetwork }

func (n *Network) state(link Link, message string, hardware *ticket.HardwareStatus) State {
	return State{Kind: KindNetwork, Link: link, Message: message, Hardware: hardware, Device: n.Address}
}

func (n *Network) dial() (net.Conn, error) {
	return net.DialTimeout("tcp", n.Address, n.Timing.Connect)
}

const unreachable = "The station can't reach the printer."

// Check asks the printer for its status.
func (n *Network) Check() State {
	conn, err := n.dial()
	if err != nil {
		return n.state(LinkNotConnected, unreachable, nil)
	}
	defer conn.Close()
	return n.state(exchange{conn, n.Timing}.look())
}

// Send transfers one job, once.
func (n *Network) Send(job ticket.Job) Result {
	conn, err := n.dial()
	if err != nil {
		return Result{Status: Failed, Code: CodeDisconnected, Message: unreachable + " Nothing was sent."}
	}
	defer conn.Close()
	return exchange{conn, n.Timing}.send(job)
}
