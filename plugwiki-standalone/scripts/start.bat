@echo off
rem PlugWiki 独立サーバー（Windows）。PlugWiki-Standalone.jar と同じフォルダーに置いて起動する
rem /plugwiki remote restart / update / rollback で終わると（終了コード 75）、起動し直す
title PlugWiki
cd /d %~dp0
set PLUGWIKI_SUPERVISED=true
:loop
java -Xms128M -Xmx1G -XX:ActiveProcessorCount=2 -jar PlugWiki-Standalone.jar
if %errorlevel%==75 goto loop
pause
