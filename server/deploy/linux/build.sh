#!/bin/sh
# Builds the Linux downloads into server/dist/linux: an archive for each processor and
# install.sh. Runs on Linux, and in Git Bash on Windows. Needs Go.
#
#   build.sh [VERSION]
set -eu
version="${1:-0.0.0-dev}"
here="$(cd "$(dirname "$0")" && pwd)"
server="$(cd "$here/../.." && pwd)"
out="$server/dist/linux"
rm -rf "$out"
mkdir -p "$out"

for arch in amd64 arm64; do
	name="orderpad-station-linux-$arch"
	mkdir "$out/$name"
	(cd "$server" && CGO_ENABLED=0 GOOS=linux GOARCH=$arch \
		go build -trimpath -ldflags "-s -w -X main.version=$version" -o "dist/linux/$name/orderpad-station" ./cmd/orderpad-station)
	cp "$here/install.sh" "$here/orderpad-station.service" "$server/cmd/orderpad-station/station.conf" "$server/../LICENSE" "$out/$name/"
	# The modes are set here because Windows has none. The installer sets its own.
	tar -C "$out" --owner=0 --group=0 --numeric-owner --mode=u=rwx,go=rx -czf "$out/$name.tar.gz" "$name"
	rm -rf "${out:?}/$name"
done
cp "$here/install.sh" "$out/"
(cd "$out" && sha256sum -- *.tar.gz install.sh >SHA256SUMS)
ls -l "$out"
