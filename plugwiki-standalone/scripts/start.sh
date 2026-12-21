#!/bin/sh
# PlugWiki 独立サーバー（Linux）。PlugWiki-Standalone.jar と同じフォルダーに置いて起動する（chmod +x start.sh）
# /plugwiki remote restart / update / rollback で終わると（終了コード 75）、起動し直す
# systemd で動かすときは、これを使わずに README の plugwiki.service を使う
cd "$(dirname "$0")" || exit 1
export PLUGWIKI_SUPERVISED=true
while :; do
  java -Xms128M -Xmx1G -XX:ActiveProcessorCount=2 -jar PlugWiki-Standalone.jar
  code=$?
  [ "$code" -eq 75 ] || exit "$code"
done
