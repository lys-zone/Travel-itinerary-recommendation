@echo off
chcp 65001 >nul
title Redis - travel_rec

rem 启动本地 Redis（免安装版），密码 redis，仅监听本机
rem 数据文件 rdb 落在 D:\tools\Redis 目录

pushd D:\tools\Redis
redis-server.exe "D:\tools\Redis\redis.windows.conf" ^
  --requirepass redis ^
  --bind 127.0.0.1 ^
  --protected-mode yes ^
  --maxmemory 256mb ^
  --maxmemory-policy allkeys-lru ^
  --save "900 1"
popd

pause
