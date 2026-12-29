package api_test

import (
	"testing"

	"orderpad/internal/printer"
)

func TestOnlyASimulatedPrinterCanRehearse(t *testing.T) {
	r := newRig(t)
	r.pair()
	mode := map[string]string{"mode": "PAPER_OUT"}
	r.want(200, "POST", "/v1/sim", mode)
	r.station.SetPrinter(printer.None{})
	r.want(404, "POST", "/v1/sim", mode)
}
