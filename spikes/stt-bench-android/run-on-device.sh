#!/bin/bash
# Run one bench job on the connected phone and pull its result.
# Usage: run-on-device.sh <adb-serial> <engine> <tag> <inputs-csv> [extra am args...]
set -uo pipefail
dev=$1 engine=$2 tag=$3 inputs=$4; shift 4
pkg=com.liveratti.digausted.sttbench
root=/sdcard/Android/data/$pkg/files
out=${OUT_DIR:-eval/data/ref-345/out}
adb -s "$dev" shell rm -f "$root/out/$tag.json" "$root/out/$tag.txt"
adb -s "$dev" shell am force-stop $pkg
adb -s "$dev" shell am start-foreground-service -n $pkg/.BenchService --es engine "$engine" --es tag "$tag" --es inputs "$inputs" "$@" > /dev/null
for _ in $(seq 1 360); do   # up to 60 min
  if adb -s "$dev" shell test -f "$root/out/$tag.json"; then
    adb -s "$dev" pull -q "$root/out/$tag.json" "$out/$tag.device.json"
    adb -s "$dev" pull -q "$root/out/$tag.txt" "$out/$tag.txt" 2>/dev/null
    cat "$out/$tag.device.json"; exit 0
  fi
  sleep 10
done
echo "timed out"; exit 1
