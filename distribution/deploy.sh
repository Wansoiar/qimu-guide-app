#!/usr/bin/env bash
# 部署齐目导览 App 下载页到生产服务器：https://admin.equavision.cn/download/
# 用法：
#   ./deploy.sh                       # 使用 qimu-guide-app 根目录最新的 *-prod-release.apk
#   ./deploy.sh /path/to/xxx.apk      # 指定 APK
# 说明：发新版本时需同步更新 index.html 里的版本号、APK 文件名、大小和 SHA-256。
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_DIR="$(dirname "$SCRIPT_DIR")"
SERVER="root@115.190.147.152"
REMOTE_DIR="/var/www/qimu-app/download"

if [ $# -ge 1 ]; then
  APK_PATH="$1"
else
  APK_PATH="$(ls -t "$APP_DIR"/qimu-guide-*-prod-release.apk 2>/dev/null | head -1 || true)"
fi

if [ -z "${APK_PATH:-}" ] || [ ! -f "$APK_PATH" ]; then
  echo "❌ 找不到 APK，请显式传入路径：./deploy.sh /path/to/app.apk"
  exit 1
fi
for f in index.html icon.png qrcode.png; do
  [ -f "$SCRIPT_DIR/$f" ] || { echo "❌ 缺少 $f"; exit 1; }
done

APK_NAME="$(basename "$APK_PATH")"
echo "==> 目标: ${SERVER}:${REMOTE_DIR}"
echo "==> APK : ${APK_NAME} ($(du -h "$APK_PATH" | cut -f1))"

ssh "$SERVER" "mkdir -p '$REMOTE_DIR'"

rsync -az "$SCRIPT_DIR/index.html" "$SCRIPT_DIR/icon.png" "$SCRIPT_DIR/qrcode.png" \
  "${SERVER}:${REMOTE_DIR}/"
rsync -az --progress "$APK_PATH" "${SERVER}:${REMOTE_DIR}/"

# 固定软链，便于以后切换最新包时保持链接不变
ssh "$SERVER" "cd '$REMOTE_DIR' && ln -sfn '$APK_NAME' qimu-guide.apk"

echo "✅ 已上传：https://admin.equavision.cn/download/"
