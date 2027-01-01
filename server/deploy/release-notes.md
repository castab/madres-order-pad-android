**Order Pad Station** keeps the orders and runs the receipt printer for the Madres Order Pad app. It prints on an Epson TM-T88V over the network.

| Runs on | Download | How |
| --- | --- | --- |
| Windows 10 (1809) or 11, 64-bit | `OrderPadStation-Setup-VERSION.exe` | Run it. It isn't signed, so Windows may warn about an unknown publisher |
| Linux with systemd, 64-bit Intel, AMD or ARM | `install.sh` | `curl -fsSL https://github.com/castab/madres-order-pad-android/releases/download/station-vVERSION/install.sh \| sudo sh -s -- --version VERSION` |
| Linux, without internet | `orderpad-station-linux-amd64.tar.gz` or `-arm64` | Unpack it and run `sudo ./install.sh` in it |
| Docker | `compose.yaml` | Put `ORDERPAD_PRINTER=` and the printer's address in a file named `.env` beside it, then `docker compose up -d` |
| GL.iNet GL-MT3000, **an experiment** not yet tried on a real one | `orderpad-station-gl-mt3000.tar.gz` | [The router guide](https://github.com/castab/madres-order-pad-android/blob/station-vVERSION/docs/ROUTER.md) |

Installing it over an earlier version keeps the orders, settings and signed-in tablets. Update the station before the app. `SHA256SUMS` holds the files' checksums.

[How to use it](https://github.com/castab/madres-order-pad-android/blob/station-vVERSION/README.md#run-the-station) · [What has been tested](https://github.com/castab/madres-order-pad-android/blob/station-vVERSION/README.md#what-has-been-verified)
