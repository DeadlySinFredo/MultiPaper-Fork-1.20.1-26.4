#!/bin/bash
# usage: start.sh <testdir> <server-name> [jdk-dir]  - (re)start one MultiPaper server container mpc-test-<name>
T=$1; S=$2; JDK=${3:-/usr/lib/jvm/java-23-temurin}
CONF=$(readlink -f "$JDK/conf")
# the Temurin JDKs link cacerts to the host trust store, which debian:12 does not have
CERTS=$(readlink -f /etc/ssl/certs/java/cacerts 2>/dev/null); [ -f "$CERTS" ] && CERTS_MOUNT="-v $CERTS:/etc/ssl/certs/java/cacerts:ro" || CERTS_MOUNT=
docker stop -t 60 "mpc-test-$S" >/dev/null 2>&1; docker container rm "mpc-test-$S" >/dev/null 2>&1
docker run -d --name "mpc-test-$S" --network mpc-test-net --user "$(id -u):$(id -g)" -e HOME=/data \
  -v "$JDK:/jdk:ro" -v "$CONF:$CONF:ro" $CERTS_MOUNT -v "$T/$S:/data" -w /data debian:12 \
  /jdk/bin/java -Xmx2g $JOPTS -jar server.jar --nogui >/dev/null || exit 1
for i in $(seq 1 60); do
  docker logs "mpc-test-$S" 2>&1 | grep -qE "Done \(|Stopping server|Encountered an unexpected" && break
  sleep 5
done
docker logs "mpc-test-$S" 2>&1 | grep -vE "Connecting to|trustAnchors|SSLException|ssl\.|Failed to request yggdrasil|spark plugin|^\s+at " | grep -iE "done \(|error|exception|connected|caused" | head -25
docker ps -a --filter "name=mpc-test-$S" --format '{{.Names}} {{.Status}}'
