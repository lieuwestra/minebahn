#!/bin/bash
# usage: tools/test-server.sh <name> <paper version> <seed> <port> <probe parts>   Runs checks on a server that only this computer can reach.
# VANILLA=1 leaves the roads out. JAR and PROBE replace the built plugins.
mkdir -p "$(dirname "$0")/../run"; cd "$(dirname "$0")/../run"; R=$PWD; D=$R/$1; mkdir -p $D/plugins/Minebahn; cd $D
ln -sfn $R/base-$2/cache cache; ln -sfn $R/base-$2/libraries libraries; ln -sfn $R/base-$2/versions versions
echo "eula=true" > eula.txt   # accepted by the project owner on 2026-12-29 for local test servers
printf "level-seed=$3\nserver-ip=127.0.0.1\nserver-port=$4\nmax-players=1\nspawn-protection=0\nview-distance=4\nenable-rcon=false\n" > server.properties
rm -f plugins/minebahn-*.jar
cp ${JAR:-$R/../build/libs/minebahn-1.0.0.jar} ${PROBE:-$R/../build/libs/minebahn-probe-1.0.0.jar} plugins/
worlds="world, probe_with, probe_reverse"; [ -n "$VANILLA" ] && worlds=world
[ -s plugins/Minebahn/config.yml ] || echo "worlds: [$worlds]" > plugins/Minebahn/config.yml
exec timeout ${LIMIT:-280} java ${JAVA_ARGS:-} -Xms1G -Xmx${HEAP:-3G} ${5:+-Dminebahn.probe=$5} ${MAP:+-Dminebahn.map=$MAP} -Dminebahn.radius=${RADIUS:-10} ${SITE:+-Dminebahn.site=$SITE} -Dminebahn.size=${SIZE:-24} -Dbstats.disabled=true -jar $R/jars/paper-$2.jar --nogui < ${INPUT:-/dev/null} > $D/out.log 2>&1
