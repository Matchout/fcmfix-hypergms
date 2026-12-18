#!/usr/bin/env bash
set -euo pipefail
XD="src/app/src/main/resources/META-INF/xposed"

printf 'com.kooritea.fcmfix.hypergms.HyperGmsEntry\n' >> "$XD/java_init.list"
sed -i 's/^minApiVersion=.*/minApiVersion=101/' "$XD/module.prop"
# 移除 GMS 作用域：fcmfix 的 ReconnectManagerFix 会 hook GMS 进程内类
# (GcmChimeraService / GcmChimeraDiagnostics / HeartbeatChimeraAlarm)，
# 被 Play Integrity 识别为 Xposed 注入 → 设备认证失败。
# 代价：ReconnectManagerFix（心跳固定/重连间隔/诊断按钮）失效。
sed -i '/^com\.google\.android\.gms/d' "$XD/scope.list"
if grep -q '^com\.google\.android\.gms' "$XD/scope.list"; then
  echo "::error::gms still present in scope.list"
  exit 1
fi

echo "--- java_init.list ---"; cat "$XD/java_init.list"
echo "--- module.prop ---";    cat "$XD/module.prop"
echo "--- scope.list ---";     cat "$XD/scope.list"
