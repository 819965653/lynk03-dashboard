#!/bin/bash
# 用法: publish_update.sh <apk> <versionCode> <versionName>
set -e
APK=$1; VC=$2; VN=$3
SHA=$(sha256sum "$APK" | cut -d' ' -f1)
for i in 1 2 3 4 5; do
  scp -o BatchMode=yes -o StrictHostKeyChecking=accept-new -o ConnectTimeout=20 -o ProxyCommand="python3 $HOME/workspace/tools/proxy_connect.py %h %p" -i ~/.ssh/id_ed25519 "$APK" root@eb.chifan8.cn:/opt/dash-debug/app.apk && break; sleep 2
done
for i in 1 2 3 4 5; do
  ssh -o BatchMode=yes -o StrictHostKeyChecking=accept-new -o ConnectTimeout=20 -o ProxyCommand="python3 $HOME/workspace/tools/proxy_connect.py %h %p" -i ~/.ssh/id_ed25519 root@eb.chifan8.cn \
    "printf '{\"versionCode\":$VC,\"versionName\":\"$VN\",\"sha256\":\"$SHA\"}' > /opt/dash-debug/update.json && cat /opt/dash-debug/update.json" && break; sleep 2
done
echo " published v$VN (code $VC) sha256=$SHA"
