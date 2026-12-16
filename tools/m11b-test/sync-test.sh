#!/bin/bash
# usage: sync-test.sh  - two running servers mpc-test-s1/s2 share one world: blocks set on one are seen on the other
cd "$(dirname "$0")"
ip() { docker inspect -f '{{(index .NetworkSettings.Networks "mpc-test-net").IPAddress}}' "mpc-test-$1"; }
r() { python3 -I rcon.py "$1" 25575 mpctest "${@:2}"; }
S1=$(ip s1); S2=$(ip s2); FAIL=0
expect() { local out; out=$(r "$1" "$2"); echo "  [$3] $2 -> $out"; [[ "$out" == *"$4"* ]] || FAIL=1; }
echo "servers on s1:"; r "$S1" servers | sed 's/§.//g'
r "$S1" "forceload add 0 0" >/dev/null; r "$S2" "forceload add 0 0" >/dev/null; sleep 3
R=$RANDOM
for b in gold_block diamond_block; do r "$S1" "setblock 0 100 0 minecraft:stone" >/dev/null; done
r "$S1" "setblock 0 100 0 minecraft:stone" >/dev/null; r "$S2" "setblock 1 100 0 minecraft:stone" >/dev/null; sleep 2
expect "$S1" "setblock 0 100 0 minecraft:gold_block" s1 "Changed the block"
expect "$S2" "setblock 1 100 0 minecraft:diamond_block" s2 "Changed the block"
sleep 3
expect "$S2" "execute if block 0 100 0 minecraft:gold_block" s2 "Test passed"
expect "$S1" "execute if block 1 100 0 minecraft:diamond_block" s1 "Test passed"
expect "$S1" "execute if block 2 100 0 minecraft:diamond_block" s1 "Test failed"
expect "$S1" "save-all flush" s1 "Saved"
[ $FAIL = 0 ] && echo "SYNC TEST PASSED" || echo "SYNC TEST FAILED"
exit $FAIL
