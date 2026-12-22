#!/bin/bash
# usage: gameplay-test.sh <testdir> <jdk-dir> <client-install-dir> <velocity-dir>  - gameplay checks across the two servers mpc-test-s1/s2 of one world (after
# sync-test.sh): redstone (lamp, piston, hopper), containers, mobs (gravity, kill), scoreboard, world border, time,
# world clocks (pause and rate, 26.3 and later), points of interest on the master, and that blocks and containers
# survive a restart of both servers. Every check runs in both directions where it makes sense: one server changes,
# the other one must see it. Two clients stand in the test area (alice on s1, bob on s2), because a server only ticks
# chunks near its players. Also checks that a player's inventory, ender chest and experience follow them to the other
# server. Needs a cluster whose servers use the Velocity secret (proxy-setup.sh). Prints GAMEPLAY TEST PASSED/FAILED.
T=$1; JDK=${2:-/usr/lib/jvm/java-23-temurin}; CLIENT=$(readlink -f "$3"); VEL=$(readlink -f "$4")
JDK25=${JDK25:-/usr/lib/jvm/java-25-openjdk}; CONF25=$(readlink -f "$JDK25/conf")
CJDK=${CJDK:-/usr/lib/jvm/java-23-temurin}; CCONF=$(readlink -f "$CJDK/conf")
cd "$(dirname "$0")"
ip() { docker inspect -f '{{(index .NetworkSettings.Networks "mpc-test-net").IPAddress}}' "mpc-test-$1"; }
r() { python3 -I rcon.py "$1" 25575 mpctest "${@:2}" | sed 's/§.//g'; }
S1=$(ip s1); S2=$(ip s2); FAIL=0
ok() { echo "  ok   $1"; }
bad() { echo "  FAIL $1"; FAIL=1; }
# until_has SERVER CMD TEXT SECONDS NAME: CMD's output contains TEXT within SECONDS (polled once a second)
until_has() { local out i; for i in $(seq 1 "$4"); do out=$(r "$1" "$2"); [[ "$out" == *"$3"* ]] && { ok "$5"; return 0; }; sleep 1; done
  bad "$5 (last: $2 -> ${out:0:160})"; echo "$5: $2 -> $out" >> "$T/gameplay-failures.txt"; return 1; }
other() { [ "$1" = "$S1" ] && echo "$S2" || echo "$S1"; }
name() { [ "$1" = "$S1" ] && echo s1 || echo s2; }

OUT=$T/gameplay; mkdir -p "$OUT"
docker stop -t 20 mpc-test-velocity mpc-test-alice mpc-test-bob >/dev/null 2>&1
docker container rm mpc-test-velocity mpc-test-alice mpc-test-bob >/dev/null 2>&1
docker run -d --name mpc-test-velocity --network mpc-test-net --network-alias s2.mpc-test --user "$(id -u):$(id -g)" -e HOME=/data \
  -v "$JDK25:/jdk:ro" -v "$CONF25:$CONF25:ro" -v "$VEL:/data" -w /data debian:13 /jdk/bin/java -Xmx512m -jar velocity.jar >/dev/null || exit 1
for i in $(seq 1 30); do docker logs mpc-test-velocity 2>&1 | grep -qE "Done \(|Exception" && break; sleep 1; done
client() { # client NAME SECONDS [HOST]: an idle client in the background, output in $OUT/NAME.out
  : > "$OUT/$1.out"
  ( sleep "$2" | docker run -i --rm --name "mpc-test-$1" --network mpc-test-net --user "$(id -u):$(id -g)" \
      -v "$CJDK:/jdk:ro" -v "$CCONF:$CCONF:ro" -v "$CLIENT:/client:ro" debian:12 \
      /jdk/bin/java -cp '/client/lib/*' multipapercloud.testclient.Main "${3:-mpc-test-velocity}" 25565 "$1" > "$OUT/$1.out" 2>&1 ) &
}
joined() { local i; for i in $(seq 1 40); do grep -q "^LOGIN 1" "$OUT/$1.out" && { ok "$1 joins through Velocity"; return 0; }; sleep 1; done; bad "$1 does not join"; return 1; }
client alice 900; joined alice; client bob 900 s2.mpc-test; joined bob; sleep 3
r "$S1" "gamemode creative alice" >/dev/null; r "$S2" "gamemode creative bob" >/dev/null
for s in "$S1" "$S2"; do r "$s" "forceload add 0 0 31 15" >/dev/null; done
sleep 3
r "$S1" "fill 0 99 0 31 99 15 minecraft:stone" >/dev/null
r "$S1" "tp alice 16 100 14" >/dev/null; r "$S2" "tp bob 18 100 14" >/dev/null
r "$S1" "fill 0 100 0 31 104 15 minecraft:air" >/dev/null
sleep 2

echo "redstone:"
z=2; for A in "$S1" "$S2"; do B=$(other "$A")
  r "$A" "setblock 1 100 $z minecraft:redstone_lamp" >/dev/null; r "$A" "setblock 2 100 $z minecraft:redstone_block" >/dev/null
  until_has "$B" "execute if block 1 100 $z minecraft:redstone_lamp[lit=true]" "passed" 15 "lamp powered on $(name "$A") is lit on $(name "$B")"
  r "$B" "setblock 2 100 $z minecraft:air" >/dev/null
  until_has "$A" "execute if block 1 100 $z minecraft:redstone_lamp[lit=false]" "passed" 15 "power removed on $(name "$B") turns the lamp off on $(name "$A")"
  r "$A" "setblock 5 100 $z minecraft:piston[facing=up]" >/dev/null; r "$A" "setblock 5 101 $z minecraft:gold_block" >/dev/null
  r "$A" "setblock 6 100 $z minecraft:redstone_block" >/dev/null
  until_has "$B" "execute if block 5 102 $z minecraft:gold_block" "passed" 15 "piston powered on $(name "$A") pushes the block, seen on $(name "$B")"
  r "$A" "setblock 9 101 $z minecraft:chest" >/dev/null; r "$A" "setblock 9 100 $z minecraft:hopper[facing=down]" >/dev/null
  r "$A" "setblock 9 99 $z minecraft:chest" >/dev/null
  r "$A" "item replace block 9 101 $z container.0 with minecraft:diamond 5" >/dev/null
  until_has "$B" "data get block 9 99 $z Items" "diamond" 20 "hopper placed on $(name "$A") moves diamonds into the lower chest, seen on $(name "$B")" ||
    for s in "$S1" "$S2"; do for y in 101 100 99; do echo "    $(name "$s") y=$y: $(r "$s" "data get block 9 $y $z Items")" | tee -a "$T/gameplay-failures.txt"; done; done
  z=$((z + 4)); done

echo "containers:"
r "$S1" "setblock 12 100 2 minecraft:barrel" >/dev/null
r "$S1" "item replace block 12 100 2 container.3 with minecraft:emerald 9" >/dev/null
until_has "$S2" "data get block 12 100 2 Items" "emerald" 10 "item put into a barrel on s1 is in the barrel on s2"
echo "  s2: $(r "$S2" "item replace block 12 100 2 container.4 with minecraft:apple 2")"
until_has "$S2" "data get block 12 100 2 Items[{Slot:4b}].id" "apple" 5 "the apple is in the barrel on s2 itself"
until_has "$S1" "data get block 12 100 2 Items[{Slot:4b}].id" "apple" 10 "item put into the barrel on s2 is in the barrel on s1"

echo "mobs:"
z=3; for A in "$S1" "$S2"; do B=$(other "$A"); tag=mpt$(name "$A")
  r "$A" "summon minecraft:zombie 20.5 103 $z.5 {Tags:[\"$tag\"],PersistenceRequired:1b}" >/dev/null
  until_has "$B" "execute if entity @e[tag=$tag]" "passed" 15 "zombie summoned on $(name "$A") exists on $(name "$B")"
  until_has "$B" "execute if entity @e[tag=$tag,x=19,y=99.5,z=$((z - 1)),dx=3,dy=1.5,dz=3]" "passed" 15 "the zombie falls to the ground (ticked), seen on $(name "$B")"
  r "$B" "kill @e[tag=$tag]" >/dev/null
  until_has "$A" "execute unless entity @e[tag=$tag]" "passed" 15 "zombie killed on $(name "$B") is gone on $(name "$A")"
  z=$((z + 6)); done

echo "scoreboard and world border:"
r "$S1" "scoreboard objectives add mpt dummy" >/dev/null
r "$S1" "scoreboard players set probe mpt 7" >/dev/null
until_has "$S2" "scoreboard players get probe mpt" "7" 10 "score set on s1 is 7 on s2"
r "$S2" "scoreboard players set probe mpt 11" >/dev/null
until_has "$S1" "scoreboard players get probe mpt" "11" 10 "score set on s2 is 11 on s1"
r "$S1" "worldborder set 2000" >/dev/null
until_has "$S2" "worldborder get" "2000" 10 "world border set on s1 is 2000 on s2"
r "$S2" "worldborder set 3000" >/dev/null
until_has "$S1" "worldborder get" "3000" 10 "world border set on s2 is 3000 on s1"

echo "time and clocks:"
daytime() { local out; out=$(r "$1" "time query daytime"); [[ "$out" =~ ([0-9]+) ]] || out=$(r "$1" "time query time"); [[ "$out" =~ ([0-9]+)[^0-9]*$ ]] && echo "${BASH_REMATCH[1]}"; }
near() { local v; v=$(daytime "$1"); [ -n "$v" ] && [ $(( (v - $2) < 0 ? $2 - v : v - $2 )) -le "$3" ]; }
r "$S1" "time set 1000" >/dev/null; sleep 2
if near "$S2" 1040 60; then ok "time set to 1000 on s1 is about 1040 on s2 two seconds later ($(daytime "$S2"))"; else bad "time set on s1 not on s2 ($(daytime "$S2"))"; fi
r "$S2" "time set 13000" >/dev/null; sleep 2
if near "$S1" 13040 60; then ok "time set to 13000 on s2 is about 13040 on s1 two seconds later ($(daytime "$S1"))"; else bad "time set on s2 not on s1 ($(daytime "$S1"))"; fi
pause=$(r "$S1" "time pause")
if [[ "$pause" != *"Unknown"* && "$pause" != *"Incorrect"* ]]; then
  sleep 2; a=$(daytime "$S2"); sleep 4; b=$(daytime "$S2")
  if [ -n "$a" ] && [ "$a" = "$b" ]; then ok "clock paused on s1 stands still on s2 ($a)"; else bad "clock paused on s1 still runs on s2 ($a -> $b)"; fi
  r "$S2" "time resume" >/dev/null; r "$S2" "time rate 10" >/dev/null; sleep 2
  a=$(daytime "$S1"); sleep 4; b=$(daytime "$S1"); d=$(( ${b:-0} - ${a:-0} ))
  if [ "$d" -ge 400 ]; then ok "clock resumed at rate 10 on s2 runs fast on s1 (+$d in 4 s)"; else bad "clock rate 10 set on s2 not on s1 (+$d in 4 s, expected about 800)"; fi
  r "$S1" "time rate 1" >/dev/null
else echo "  --   no world clock pause/rate in this version"; fi

echo "player data across servers:"
r "$S1" "clear alice" >/dev/null; r "$S1" "give alice minecraft:diamond 7" >/dev/null
r "$S1" "item replace entity alice enderchest.0 with minecraft:emerald 3" >/dev/null
r "$S1" "xp set alice 5 levels" >/dev/null; sleep 2
docker stop -t 5 mpc-test-alice >/dev/null 2>&1
for i in $(seq 1 20); do docker ps -a --format '{{.Names}}' | grep -qx mpc-test-alice || break; sleep 1; done
sleep 3; mv "$OUT/alice.out" "$OUT/alice-s1.out"
client alice 600 s2.mpc-test; joined alice; sleep 3
until_has "$S1" "servers" "s2" 1 "servers list" >/dev/null
r "$S1" servers | tr -d '\r' > "$OUT/servers-after-switch.txt"
if grep -qE '^\[s1\].* 0 players' "$OUT/servers-after-switch.txt" && grep -qE '^\[s2\].* 2 players' "$OUT/servers-after-switch.txt"; then ok "alice is a player of s2 now (s1: 0, s2: 2)"; else bad "alice did not move to s2: $(tr '\n' ' ' < "$OUT/servers-after-switch.txt")"; fi
until_has "$S2" "data get entity alice Inventory" "diamond" 10 "alice's diamonds from s1 are in her inventory on s2"
until_has "$S2" "data get entity alice EnderItems" "emerald" 10 "alice's ender chest from s1 is there on s2"
until_has "$S2" "xp query alice levels" "5" 10 "alice's 5 levels from s1 are there on s2"

echo "points of interest:"
r "$S1" "setblock 25 100 12 minecraft:red_bed[part=foot,facing=north]" >/dev/null
r "$S1" "setblock 25 100 11 minecraft:red_bed[part=head,facing=north]" >/dev/null
r "$S2" "setblock 28 100 12 minecraft:composter" >/dev/null
sleep 2; r "$S1" "save-all flush" >/dev/null; r "$S2" "save-all flush" >/dev/null; sleep 5
POI=$(find "$T/master" -type d -name poi | head -1)
if [ -n "$POI" ] && [ -n "$(find "$POI" -name '*.mca' -size +0)" ]; then ok "the master stores points of interest ($POI)"; else bad "no poi region file on the master"; fi

docker stop -t 5 mpc-test-alice mpc-test-bob >/dev/null 2>&1 # no wait: the clients' sleep 900 would block it
docker stop -t 20 mpc-test-velocity >/dev/null 2>&1; docker logs mpc-test-velocity > "$OUT/velocity.log" 2>&1
docker container rm mpc-test-velocity >/dev/null 2>&1

echo "restart:"
r "$S1" "setblock 0 101 0 minecraft:emerald_block" >/dev/null; sleep 2
r "$S1" "save-all flush" >/dev/null; r "$S2" "save-all flush" >/dev/null; sleep 3
./start.sh "$T" s1 "$JDK" >/dev/null; ./start.sh "$T" s2 "$JDK" >/dev/null
S1=$(ip s1); S2=$(ip s2)
for s in "$S1" "$S2"; do r "$s" "forceload add 0 0 31 15" >/dev/null; done; sleep 5
until_has "$S2" "execute if block 0 101 0 minecraft:emerald_block" "passed" 20 "block set before the restart is there on s2 after it"
until_has "$S1" "data get block 12 100 2 Items" "emerald" 20 "barrel content survives the restart (s1)"
until_has "$S2" "scoreboard players get probe mpt" "11" 10 "score survives the restart (s2)"
until_has "$S1" "execute if block 5 102 2 minecraft:gold_block" "passed" 10 "pushed block survives the restart (s1)"

NOISE='Connection reset by peer|trustAnchors|SSLException|SSLHandshake|ssl\.|yggdrasil|WorldUUID|EOFException'
for s in s1 s2; do
  grep -E "Exception|Error:" "$T/$s/logs/latest.log" | grep -vE "$NOISE" > "$T/$s-gameplay-exceptions.txt"
  if [ -s "$T/$s-gameplay-exceptions.txt" ]; then bad "exceptions in the log of $s"; head -3 "$T/$s-gameplay-exceptions.txt" | sed 's/^/    /'; else ok "no exceptions in the log of $s"; fi
done
[ $FAIL = 0 ] && echo "GAMEPLAY TEST PASSED" || echo "GAMEPLAY TEST FAILED"
exit $FAIL
