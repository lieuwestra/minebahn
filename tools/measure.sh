#!/bin/bash
# usage: tools/measure.sh <label> [seed ...]   Plans the network for several seeds at once and prints the quality numbers. MAP sets the radius.
cd "$(dirname "$0")/.." || exit 1
label=$1; shift; [ $# -eq 0 ] && set -- 1234 987654321 -77001
port=25610
for s in "$@"; do MAP=${MAP:-2500} LIMIT=${LIMIT:-115} nice -n 10 tools/test-server.sh q-$label$s 26.3 $s $port network & port=$((port+1)); done; wait
for s in "$@"; do echo "== seed $s"; grep -E "PROBE network|ERROR|FAILED" run/q-$label$s/out.log | sed 's/.*PROBE network: //' | grep -v "map written" | cut -c1-1600; done
