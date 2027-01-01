#!/bin/bash
# usage: masters-test.sh <testdir> <jdk> <case> - two or three masters and two servers; the test directory has master/, s1/, s2/ as
# for cluster.sh. case kill: the active master is killed twice under load; pause: it hangs and comes back; three: three
# masters, one after the other fails; password: wrong and missing passwords, nothing readable on the wire; plain: no password
# (control for the wire check, everything still has to work); stale: a standby that missed something must not take over; split: two
# masters lose each other, the servers do not; link: three masters, the active one and one standby lose each other; isolated: the
# active one of three loses both; plugins: a plugin put into the folder of the master (environment PLUGIN: a jar that logs
# "MPCPLUGIN tick") reaches all servers and the standby, and goes again when it is deleted there. Prints MASTERS TEST PASSED/FAILED.
T=$1; J=$2; K=$3; cd "$(dirname "$0")"; CONF=$(readlink -f "$J/conf"); FAIL=0; PW=mpc-$RANDOM-test; N=2; case $K in three|link|isolated) N=3;; esac; LINKS=; case $K in split|link|isolated) LINKS=1;; esac; [ $K = plain ] && PW=
ok() { echo "  ok   $1"; }; bad() { echo "  FAIL $1"; FAIL=1; }; check() { local n=$1; shift; if "$@"; then ok "$n"; else bad "$n"; fi; }
ip() { docker inspect -f '{{(index .NetworkSettings.Networks "mpc-test-net").IPAddress}}' "mpc-test-$1"; }
r() { timeout ${3:-25} python3 -I rcon.py "$(ip $1)" 25575 mpctest "$2" 2>&1 | sed 's/§.//g' | tail -1; }
name() { [ $1 = 1 ] && echo master || echo master$1; }; mlog() { docker logs mpc-test-$(name $1) 2>&1; }
until_true() { local i; for i in $(seq 1 $1); do "${@:2}" && return 0; sleep 0.5; done; return 1; }
has() { mlog $1 | tail -n +${3:-1} | grep -q "$2"; }; lines() { mlog $1 | wc -l; }
state() { for i in $(seq 1 $N); do [ "$(docker inspect -f '{{.State.Status}}' mpc-test-$(name $i) 2>/dev/null)" = running ] && [ "$(mlog $i | grep -oE 'is active now|no longer active|Standby: master' | tail -1)" = "is active now" ] && echo $i; done; }
one_active() { ACTIVE=$(state); [ "$(echo $ACTIVE | wc -w)" = 1 ]; }
copies() { [ "$(mlog $1 | grep -c 'complete copy of')" -gt "${2:-0}" ]; }
for i in $(seq 1 $N); do [ $i = 1 ] || { mkdir -p $T/master$i; cp $T/master/master.jar $T/master$i/; }
  peers=$(for j in $(seq 1 $N); do [ $j = $i ] || { [ $LINKS ] && printf 'peer%s-%s:35353,' $j $i || printf 'mpc-test-%s:35353,' $(name $j); }; done); printf 'password=%s\npeers=%s\ntimeout-seconds=5\n' "$PW" "$peers" > $T/$(name $i)/master.properties; done
all=$(for j in $(seq 1 $N); do printf 'mpc-test-%s:35353,' $(name $j); done)
for s in s1 s2; do python3 -I - $T/$s/multipaper.yml "${all%,}" "$PW" <<'PY'
import re,sys
p,a,w=sys.argv[1:]; s=open(p).read(); s=re.sub(r'(?m)^(\s*)master-address:.*$',lambda m:f"{m[1]}master-address: {a}\n{m[1]}password: '{w}'",s); open(p,'w').write(s)
PY
done
docker network create mpc-test-net >/dev/null 2>&1
startmaster() { docker run -d --name mpc-test-$(name $1) --network mpc-test-net --user "$(id -u):$(id -g)" -v "$J:/jdk:ro" -v "$CONF:$CONF:ro" -v "$T/$(name $1):/data" -w /data debian:12 /jdk/bin/java -Xmx512m -jar master.jar 35353 >/dev/null; }
for i in $(seq 1 $N); do startmaster $i; done
# with LINKS each pair of masters has a network of its own that can be cut
net() { [ $1 -lt $2 ] && echo mpc-test-net-$1$2 || echo mpc-test-net-$2$1; }; plug() { docker network connect --alias peer$1-$2 $(net $1 $2) mpc-test-$(name $1); }
cutlink() { docker network disconnect $(net $1 $2) mpc-test-$(name $2); echo "       cut: master $1 - master $2"; }
[ $LINKS ] && for i in $(seq 1 $N); do for j in $(seq $((i+1)) $N); do docker network create $(net $i $j) >/dev/null; plug $i $j; plug $j $i; done; done
saves() { r s1 "save-all flush" >/dev/null; r s2 "save-all flush" >/dev/null; }; active_is() { one_active && [ $ACTIVE = $1 ]; }
# records every packet of a container except rcon (that is the test itself)
sniff() { docker run -d --name mpc-test-sniff-$1 --network container:$(docker inspect -f '{{.Id}}' mpc-test-$1) -v "$T:/out" debian:12 perl -e '
  socket(S,17,3,unpack("S>",pack("S",3))) or die $!; open(O,">","/out/wire-$ARGV[0].bin"); O->autoflush(1);
  while(defined recv(S,$b,70000,0)){ next if length $b<54; my $o=14+4*(ord(substr $b,14,1)&15); next if ord(substr $b,23,1)!=6; my($x,$y)=unpack("nn",substr $b,$o,4); next if $x==25575||$y==25575; print O substr($b,$o); }' $1 >/dev/null; }
if [ $K = password ] || [ $K = plain ]; then
  sniff master; sniff master2; sed -i 's/compression-threshold: .*/compression-threshold: 64/; s/consolidation-delay: .*/consolidation-delay: 2/' $T/s?/multipaper.yml; fi
# a cold start may elect twice: remember the active one only when that is over
check "exactly one of $N masters becomes active" until_true 40 one_active; sleep 5; until_true 40 one_active; echo "       active: master $ACTIVE"
./start.sh $T s1 $J >/dev/null & ./start.sh $T s2 $J >/dev/null; wait
for s in s1 s2; do r $s "forceload add 0 0 31 15" >/dev/null; done; sleep 3; [ -e $T/wire-master.bin ] && sniff s2
B=0; put() { local out; B=$((B+1)); out=$(r $1 "setblock $((B%32)) $((100+B/32)) 1 minecraft:gold_block"); [[ "$out" == *Changed* ]] || { echo "       block $B on $1: $out"; return 1; }; }
allthere() { local n=0 i; for i in $(seq 1 $B); do [[ "$(r $1 "execute if block $((i%32)) $((100+i/32)) 1 minecraft:gold_block")" == *passed* ]] || n=$((n+1)); done; echo "       $1: $n of $B blocks missing"; [ $n = 0 ]; }
for i in 1 2 3 4; do put s$((i%2+1)); done
standby() { for i in $(seq 1 $N); do [ $i = $ACTIVE ] || echo $i; done; }
# the second election can come later than that, with the servers already running
until_true 40 one_active
for i in $(standby); do check "master $i has a complete copy" until_true 60 copies $i; done
gap() { # how long do the servers stand still
  local t0=$(date +%s%N); put s1 && put s2 && echo "       both servers go on after $(( ($(date +%s%N)-t0)/1000000 )) ms"; }
case $K in
kill|three)
  for round in 1 2; do one_active; old=$ACTIVE; (for i in 1 2 3 4 5 6; do r s1 "save-all flush" >/dev/null; done) & sleep 0.3; put s2; docker kill mpc-test-$(name $old) >/dev/null; check "round $round: the servers go on after master $old was killed" gap; wait
    check "round $round: another master is active" until_true 40 one_active; echo "       active: master $ACTIVE"; for i in 1 2 3; do put s$((i%2+1)); done
    c=$(mlog $old | grep -c 'complete copy of'); docker start mpc-test-$(name $old) >/dev/null; check "round $round: the killed one comes back as a standby with a complete copy" until_true 80 copies $old $c; check "still only one active" one_active; done;;
pause)
  one_active; old=$ACTIVE; l=$(lines $old); c=$(mlog $old | grep -c 'complete copy of'); other=$(for i in 1 2; do [ $i = $old ] || echo $i; done); lo=$(lines $other); docker pause mpc-test-$(name $old) >/dev/null; check "the servers go on while master $old hangs" gap; check "the other one takes over" until_true 80 has $other "is active now" $lo; put s1; put s2; docker unpause mpc-test-$(name $old) >/dev/null
  check "the old one steps back" until_true 40 has $old "no longer active" $l; for i in 1 2 3; do put s$((i%2+1)); done; check "still only one active" one_active; check "it copies the new one" until_true 80 copies $old $c;;
stale)
  one_active; old=$ACTIVE; sb=$(standby); l=$(lines $sb); docker pause mpc-test-$(name $sb) >/dev/null; put s1; put s2; saves; check "the active one goes on without the standby" until_true 40 has $old "no longer a copy"
  for i in 1 2 3 4 5 6; do put s$((i%2+1)); done; saves; sleep 1; docker kill mpc-test-$(name $old) >/dev/null; docker unpause mpc-test-$(name $sb) >/dev/null
  check "the standby knows that it is not up to date" until_true 60 has $sb "has newer files" $l; sleep 8; check "it does not take over" bash -c "! docker logs mpc-test-$(name $sb) 2>&1 | grep -q 'is active now'"
  c=$(mlog $sb | grep -c 'complete copy of'); docker start mpc-test-$(name $old) >/dev/null; check "the old one is active again" until_true 60 active_is $old; check "the servers go on" gap; check "the standby copies what it missed" until_true 80 copies $sb $c
  docker pause mpc-test-$(name $sb) >/dev/null; put s1; put s2; saves; sleep 9; put s1; put s2; saves; c=$(mlog $sb | grep -c 'complete copy of'); docker kill mpc-test-$(name $old) mpc-test-$(name $sb) >/dev/null; docker start mpc-test-$(name $sb) >/dev/null; sleep 12
  check "after a cold start the outdated one alone does not take over" bash -c "! docker logs mpc-test-$(name $sb) 2>&1 | grep -q 'is active now'"; docker start mpc-test-$(name $old) >/dev/null; check "with both the newer one is active" until_true 60 active_is $old; check "the servers go on again" gap; check "the standby copies it again" until_true 80 copies $sb $c;;
split)
  one_active; old=$ACTIVE; sb=$(standby); cutlink $old $sb; put s1; put s2; saves; sleep 14; for i in 1 2 3 4; do put s$((i%2+1)); done; saves; check "still only master $old is active" active_is $old
  c=$(mlog $sb | grep -c 'complete copy of'); plug $sb $old; check "the standby copies again when it is back" until_true 100 copies $sb $c; docker kill mpc-test-$(name $old) >/dev/null; check "now it can take over" gap; docker start mpc-test-$(name $old) >/dev/null;;
link)
  one_active; old=$ACTIVE; set -- $(standby); x=$1; y=$2; cutlink $old $x; put s1; put s2; saves; sleep 14; for i in 1 2 3 4; do put s$((i%2+1)); done; saves; check "still only master $old is active" active_is $old
  docker kill mpc-test-$(name $old) >/dev/null; check "the servers go on" gap; check "master $y takes over, master $x missed something" until_true 60 active_is $y; plug $x $old; c=$(mlog $old | grep -c 'complete copy of'); docker start mpc-test-$(name $old) >/dev/null; check "the old one becomes a standby" until_true 80 copies $old $c; check "still only one active" active_is $y;;
isolated)
  one_active; old=$ACTIVE; l=$(lines $old); set -- $(standby); cutlink $1 $old; cutlink $2 $old; put s1; put s2; saves; check "the old one steps back" until_true 60 has $old "no longer active" $l; check "the servers go on" gap; check "another one is active" until_true 60 one_active; for i in 1 2 3 4; do put s$((i%2+1)); done
  c=$(mlog $old | grep -c 'complete copy of'); plug $old $1; plug $old $2; check "the old one becomes a standby" until_true 80 copies $old $c; check "still only one active" one_active;;
plugins)
  dir() { echo $T/$(name $1)/synced-server-files/plugins; }; jar=$(basename "$PLUGIN"); restart() { for s in s1 s2; do docker stop -t 60 mpc-test-$s >/dev/null; docker start mpc-test-$s >/dev/null; done; sleep 5; until_true 160 r2 && for s in s1 s2; do r $s "forceload add 0 0 31 15" >/dev/null; done; sleep 3; }
  r2() { [[ "$(r s1 list 5)" == *players* && "$(r s2 list 5)" == *players* ]]; }; told() { [ "$(docker logs mpc-test-$1 2>&1 | grep -c "Plugins have changed on the master.*$jar")" -ge $2 ]; }
  one_active; old=$ACTIVE; sb=$(standby); check "the masters have the folder" [ -d $(dir $old) -a -d $(dir $sb) ]; cp "$PLUGIN" $(dir $old)/$jar
  check "the standby gets the plugin" until_true 60 cmp -s "$PLUGIN" $(dir $sb)/$jar; for s in s1 s2; do check "$s says that it needs a restart" until_true 120 told $s 1; done
  restart; for s in s1 s2; do check "$s runs the plugin" bash -c "docker logs mpc-test-$s 2>&1 | grep -q 'MPCPLUGIN tick'"; done; put s1; put s2
  docker kill mpc-test-$(name $old) >/dev/null; check "the other master takes over" gap; c=$(mlog $old | grep -c 'complete copy of'); docker start mpc-test-$(name $old) >/dev/null; check "the old one becomes a standby" until_true 80 copies $old $c; sleep 12
  for s in s1 s2; do check "$s has nothing to say after the takeover" bash -c "[ \$(docker logs mpc-test-$s 2>&1 | grep -c 'Plugins have changed on the master') = 1 ]"; done
  mv $(dir $sb)/$jar $T/; check "deleted here means deleted on the standby" until_true 60 [ ! -e $(dir $old)/$jar ]; for s in s1 s2; do check "$s says that it needs a restart" until_true 120 told $s 2; done
  restart; for s in s1 s2; do check "$s runs without the plugin and keeps the jar aside" bash -c "[ ! -e $T/$s/plugins/$jar -a -e $T/$s/removed-plugins/$jar ] && ! docker logs mpc-test-$s 2>&1 | tac | sed '/Starting minecraft server/q' | grep -q 'MPCPLUGIN'"; done; one_active;;
plain) for i in 1 2 3 4 5 6; do put s$((i%2+1)); done;;
password)
  sed -i "s/password: .*/password: 'wrong'/" $T/s2/multipaper.yml; docker stop -t 30 mpc-test-s2 >/dev/null; docker start mpc-test-s2 >/dev/null; sleep 12
  check "a server with a wrong password stays out" bash -c "docker logs mpc-test-s2 2>&1 | grep -q 'Encrypted login failed'"; check "the other one goes on" put s1
  python3 -I - $(ip $(name $ACTIVE)) > $T/raw.txt <<'PY'
import socket,struct,sys
s=socket.create_connection((sys.argv[1],35353),5); s.settimeout(5)
b=bytes([0,0])+bytes([3])+b'bad'+b'\0'*16; s.sendall(bytes([len(b)])+b)
try: d=s.recv(100)
except Exception as e: d=repr(e).encode()
print('closed' if d==b'' or b'reset' in d.lower() else d)
PY
  check "a client that skips the login is cut off" grep -q closed $T/raw.txt; docker kill mpc-test-s2 >/dev/null; sed -i "s/password: .*/password: '$PW'/" $T/s2/multipaper.yml; ./start.sh $T s2 $J >/dev/null; r s2 "forceload add 0 0 31 15" >/dev/null; sleep 3;;
esac
sleep 2; check "no block is missing on s1" allthere s1; check "no block is missing on s2" allthere s2
if [ $K = password ] || [ $K = plain ]; then
  for w in master master2 s2; do n=$(grep -aoE 'world|minecraft:|gold_block' $T/wire-$w.bin | wc -l); echo "       $w: $(stat -c %s $T/wire-$w.bin) bytes recorded, $n readable names"
    [ $K = plain ] && check "control: without a password the traffic of $w is readable" [ $n -gt 0 ] || { [ $K = plain ] || check "nothing readable in the traffic of $w" [ $n = 0 -a $(stat -c %s $T/wire-$w.bin) -gt 20000 ]; }; done
  check "the servers use compression" bash -c "docker logs mpc-test-s1 2>&1 | grep -q 'Using compression'"; fi
one_active; last=$(standby | head -1); check "master $last is a complete copy" until_true 60 copies $last
docker stop -t 60 mpc-test-s1 mpc-test-s2 >/dev/null; for i in $(seq 1 $N); do docker kill mpc-test-$(name $i) >/dev/null 2>&1; done
# only the copy is left: does it have everything?
sed -i 's/^peers=.*/peers=/' $T/$(name $last)/master.properties; docker start mpc-test-$(name $last) >/dev/null; sleep 2; d=$(docker logs mpc-test-s1 2>&1 | grep -c "Done ("); docker start mpc-test-s1 >/dev/null; until_true 160 bash -c "[ \$(docker logs mpc-test-s1 2>&1 | grep -c 'Done (') -gt $d ]"; r s1 "forceload add 0 0 31 15" >/dev/null; sleep 3
check "after a restart with master $last alone everything is there" allthere s1
for i in $(seq 1 $N); do mlog $i > $T/$(name $i).txt; done; e=$(cat $T/master*.txt | grep -E "Exception|Error" | grep -cvE "^Closing .*(Connection reset|Broken pipe)|^Closing [^(]*: .*(DecoderException|SecurityException)"); check "no errors in the logs of the masters ($e)" [ $e = 0 ]
docker ps -aq --filter name=mpc-test- | xargs -r docker container rm -f >/dev/null 2>&1; docker network rm mpc-test-net mpc-test-net-12 mpc-test-net-13 mpc-test-net-23 >/dev/null 2>&1
[ $FAIL = 0 ] && echo "MASTERS TEST PASSED" || echo "MASTERS TEST FAILED"
