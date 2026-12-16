#!/bin/bash
# usage: player-test.sh <testdir> <client-install-dir> <velocity-dir>
# Needs a running cluster (cluster.sh) whose servers use the Velocity secret (proxy-setup.sh). Starts Velocity
# (mpc-test-velocity, JDK 25), then two headless clients through it: alice lands on s1, bob joins s2 through the
# forced host s2.mpc-test (a network alias of the proxy). Velocity's /server between two servers of one MultiPaper
# cluster is turned away by MultiPaper ("You are already logged in", 1.20.1 alike), so the test does not use it. Checks: both join through Velocity, each sees the other (tab list and player entity) across the two
# servers, and a pig summoned on s1 next to alice shows up for bob on s2. Prints PLAYER TEST PASSED/FAILED.
T=$1; CLIENT=$(readlink -f "$2"); VEL=$(readlink -f "$3")
JDK25=${JDK25:-/usr/lib/jvm/java-25-openjdk}; CONF25=$(readlink -f "$JDK25/conf")
JDK=${JDK:-/usr/lib/jvm/java-23-temurin}; CONF=$(readlink -f "$JDK/conf")
cd "$(dirname "$0")"
ip() { docker inspect -f '{{(index .NetworkSettings.Networks "mpc-test-net").IPAddress}}' "mpc-test-$1"; }
r() { python3 -I rcon.py "$1" 25575 mpctest "${@:2}"; }
FAIL=0
check() { local name=$1; shift; if "$@"; then echo "  ok   $name"; else echo "  FAIL $name"; FAIL=1; fi; }
says() { grep -qE "$2" "$OUT/$1.out"; }
OUT=$T/player-test; mkdir -p "$OUT"; : > "$OUT/alice.out"; : > "$OUT/bob.out"

docker stop -t 20 mpc-test-velocity mpc-test-alice mpc-test-bob >/dev/null 2>&1
docker container rm mpc-test-velocity mpc-test-alice mpc-test-bob >/dev/null 2>&1
docker run -d --name mpc-test-velocity --network mpc-test-net --network-alias s2.mpc-test --user "$(id -u):$(id -g)" -e HOME=/data \
  -v "$JDK25:/jdk:ro" -v "$CONF25:$CONF25:ro" -v "$VEL:/data" -w /data debian:13 \
  /jdk/bin/java -Xmx512m -jar velocity.jar >/dev/null || exit 1
for i in $(seq 1 30); do docker logs mpc-test-velocity 2>&1 | grep -qE "Done \(|Exception" && break; sleep 1; done

client() { # client NAME STDIN-SCRIPT [HOST]: runs in the background, output in $OUT/NAME.out
  ( bash -c "$2" | docker run -i --rm --name "mpc-test-$1" --network mpc-test-net --user "$(id -u):$(id -g)" \
      -v "$JDK:/jdk:ro" -v "$CONF:$CONF:ro" -v "$CLIENT:/client:ro" debian:12 \
      /jdk/bin/java -cp '/client/lib/*' multipapercloud.testclient.Main "${3:-mpc-test-velocity}" 25565 "$1" \
      > "$OUT/$1.out" 2>&1 ) &
}
wait_for() { for i in $(seq 1 "$3"); do says "$1" "$2" && return 0; sleep 1; done; return 1; }

client alice "sleep 75"
check "alice joins through Velocity (lands on s1)" wait_for alice "^LOGIN 1" 40
client bob "sleep 60" s2.mpc-test
check "bob joins through Velocity (forced host s2.mpc-test)" wait_for bob "^LOGIN 1" 40
on_both() { r "$(ip s1)" servers | sed 's/§.//g' | tr -d '\r' > "$OUT/servers.txt"
  grep -qE '^\[s1\].* 1 players?' "$OUT/servers.txt" && grep -qE '^\[s2\].* 1 players?' "$OUT/servers.txt"; }
wait_both() { for i in $(seq 1 10); do on_both && return 0; sleep 1; done; return 1; }
check "MultiPaper /servers: alice on s1, bob on s2 (one player each)" wait_both
echo "  $(tr '\n' ' ' < "$OUT/servers.txt")"
if ! on_both; then
  # with both players on one server the checks below would prove nothing about MultiPaper
  echo "  FAIL players are not on s1 and s2: visibility and entity checks not run"; FAIL=1
else
S1=$(ip s1); S2=$(ip s2)
sleep 5
echo "  s1 list: $(r "$S1" list | sed 's/§.//g')"
echo "  s2 list: $(r "$S2" list | sed 's/§.//g')"
check "alice (s1) has bob (s2) in her tab list" wait_for alice "^PLAYERINFO bob" 10
check "alice (s1) sees bob's player entity" wait_for alice "^ENTITY PLAYER bob" 10
check "bob (s2) has alice (s1) in his tab list" wait_for bob "^PLAYERINFO alice" 10
check "bob (s2) sees alice's player entity" wait_for bob "^ENTITY PLAYER alice" 10
echo "  summon on s1: $(r "$S1" 'execute at alice run summon minecraft:pig ~1 ~ ~1' | sed 's/§.//g')"
check "the pig summoned on s1 shows up for bob on s2" wait_for bob "^ENTITY PIG" 20
check "the pig shows up for alice on s1" wait_for alice "^ENTITY PIG" 5
fi

docker stop -t 5 mpc-test-alice mpc-test-bob >/dev/null 2>&1; wait
sleep 2
# known noise: no CA certificates in the containers (yggdrasil/SSL), WorldUUID EOF on a fresh world
NOISE='trustAnchors|SSLException|SSLHandshake|ssl\.|yggdrasil|WorldUUID|EOFException'
for s in s1 s2; do
  grep -E "Exception|Error:" "$T/$s/logs/latest.log" | grep -vE "$NOISE" > "$OUT/$s-exceptions.txt"
  check "no exceptions in the log of $s during the test" test ! -s "$OUT/$s-exceptions.txt"
  head -3 "$OUT/$s-exceptions.txt" | sed 's/^/    /'
done
docker stop -t 20 mpc-test-velocity >/dev/null 2>&1; docker logs mpc-test-velocity > "$OUT/velocity.log" 2>&1
docker container rm mpc-test-velocity >/dev/null 2>&1
echo "  client output: $OUT/alice.out, $OUT/bob.out; proxy log: $OUT/velocity.log"
[ $FAIL = 0 ] && echo "PLAYER TEST PASSED" || echo "PLAYER TEST FAILED"
exit $FAIL
