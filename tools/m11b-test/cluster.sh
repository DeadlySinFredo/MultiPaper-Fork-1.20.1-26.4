#!/bin/bash
# usage: cluster.sh <testdir> [jdk-dir]  - restart master, s1, s2 cleanly (servers first, 60 s grace)
T=$1; JDK=${2:-/usr/lib/jvm/java-23-temurin}; CONF=$(readlink -f "$JDK/conf")
cd "$(dirname "$0")"
docker stop -t 60 mpc-test-s2 mpc-test-s1 >/dev/null 2>&1
docker stop -t 30 mpc-test-master >/dev/null 2>&1
docker container rm mpc-test-s2 mpc-test-s1 mpc-test-master >/dev/null 2>&1
docker network inspect mpc-test-net >/dev/null 2>&1 || docker network create mpc-test-net >/dev/null
docker run -d --name mpc-test-master --network mpc-test-net --user "$(id -u):$(id -g)" \
  -v "$JDK:/jdk:ro" -v "$CONF:$CONF:ro" -v "$T/master:/data" -w /data debian:12 \
  /jdk/bin/java -Xmx512m -jar master.jar 35353 >/dev/null || exit 1
sleep 3
./start.sh "$T" s1 "$JDK" | tail -3
./start.sh "$T" s2 "$JDK" | tail -3
