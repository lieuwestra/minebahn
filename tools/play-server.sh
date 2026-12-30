#!/bin/bash
# usage: tools/play-server.sh [seed] [port]   A local server to walk around in, with a menu of road examples (/function tour:menu).
# Only this computer can connect, at localhost (port 25565 unless given). The first player to join becomes operator.
# Console commands: echo "stop" > run/play<seed>/console
seed=${1:-1234}; port=${2:-25565}; cd "$(dirname "$0")/.." || exit 1
D=run/play$seed
if [ ! -s $D/tour.txt ]; then
  echo "Generating the land along the roads and looking for examples; this takes a few minutes."
  MAP=${MAP:-1500} LIMIT=600 nice -n 10 tools/test-server.sh play$seed 26.3 $seed $((port + 100)) tour
  grep -o "tour: .*/tp @s .*" $D/out.log > $D/tour.txt || { echo "No examples found; see $D/out.log"; exit 1; }
fi
python3 tools/tour-menu.py $D || exit 1
rm -f $D/plugins/minebahn-*.jar; cp build/libs/minebahn-1.0.0.jar $D/plugins/
echo "worlds: [world]" > $D/plugins/Minebahn/config.yml
cat > $D/server.properties <<P
level-seed=$seed
server-ip=127.0.0.1
server-port=$port
online-mode=true
white-list=false
max-players=2
gamemode=creative
difficulty=peaceful
spawn-protection=0
view-distance=12
simulation-distance=6
enable-rcon=false
motd=Minebahn, seed $seed
P
cd $D || exit 1
rm -f console; mkfifo console; exec 3<> console
: > play.log
( while ! name=$(grep -oPm1 '\]: \K\w+(?= joined the game)' play.log); do sleep 1; done
  echo "op $name" >&3; sleep 1
  echo "execute as $name run function tour:menu" >&3 ) & helper=$!
trap 'kill $helper 2>/dev/null; rm -f console' EXIT
java -Xms1G -Xmx4G -Dbstats.disabled=true -jar ../jars/paper-26.3.jar --nogui <&3 > play.log 2>&1 & server=$!
trap 'kill $server; wait $server' TERM INT
wait $server
