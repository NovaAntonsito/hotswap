#!/bin/bash
# Usage: all.sh <java> <folder with the NovaQoL jars> [scenario...]. Two games at a time.
cd "$(dirname "$0")/../.."; J=$1; NOVA=$2; shift 2
if [ $# -eq 0 ]; then set -- soak-sample soak-novaqol world refusals title shots remote; [ "$LOADER" = forge ] || set -- "$@" mixins mixins-startup mixins-shots; fi
printf '%s\n' "$@" | xargs -P 2 -I{} sh -c "src/ingame/run.sh {} $J $NOVA > /tmp/hotswap-$LOADER{}.txt 2>&1"
for s in "$@"; do cat /tmp/hotswap-$LOADER$s.txt; done
! grep -hq '^FAIL' $(printf "/tmp/hotswap-$LOADER%s.txt " "$@")
