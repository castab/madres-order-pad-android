#!/bin/sh
# Installed as /usr/bin/orderpad: the station's commands, pointed at its data.
#   orderpad access mint | cancel | status | revoke     orderpad backup NEW-DIRECTORY
export ORDERPAD_DATA=/etc/orderpad
exec /usr/lib/orderpad/orderpad-station "$@"
