#!/bin/bash
# usage: tools/test-server.sh <name> <paper version> <seed> <port> <probe parts>   Local feasibility runs only.
mkdir -p "$(dirname "$0")/../run"; cd "$(dirname "$0")/../run"; R=$PWD; D=$R/$1; mkdir -p $D/plugins; cd $D
ln -sfn $R/base-$2/cache cache; ln -sfn $R/base-$2/libraries libraries; ln -sfn $R/base-$2/versions versions
echo "eula=true" > eula.txt   # accepted by the project owner on 2026-12-29 for local test servers
printf "level-seed=$3\nserver-ip=127.0.0.1\nserver-port=$4\nmax-players=1\nspawn-protection=0\nview-distance=4\nenable-rcon=false\n" > server.properties
cp ${JAR:-$R/../build/libs/village-roads-0.1.0-SNAPSHOT.jar} plugins/
exec timeout ${LIMIT:-280} java ${JAVA_ARGS:-} -Xms1G -Xmx3G ${5:+-Dvillageroads.probe=$5} ${MAP:+-Dvillageroads.map=$MAP} -Dvillageroads.radius=${RADIUS:-10} -Dbstats.disabled=true -jar $R/jars/paper-$2.jar --nogui < ${INPUT:-/dev/null} > $D/out.log 2>&1
