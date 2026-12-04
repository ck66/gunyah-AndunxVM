#!/bin/bash
# AndnuxVM 一键发布到 GitHub（源码 + APK Release）
# 用法：./publish.sh ghp_你的classic_token
# token 需要 repo 权限（Settings → Developer settings → Personal access tokens → Tokens (classic) → Generate new token → 勾选 repo）

set -e
TOKEN="$1"
if [ -z "$TOKEN" ]; then
  echo "用法: ./publish.sh <GitHub classic token (repo 权限)>"
  exit 1
fi

REPO="hetianming/gunyah-AndunxVM"
TAG="v3.0.10"
APK="releases/AndnuxVM-v3.0.10.apk"
cd "$(dirname "$0")"

echo "==> 1/3 推送源码到 $REPO (main)"
git remote set-url origin "https://oauth2:${TOKEN}@github.com/${REPO}.git"
git push -u origin main
# 推完把 remote 恢复成不带 token 的干净地址，避免 token 留在 .git/config
git remote set-url origin "https://github.com/${REPO}.git"

echo "==> 2/3 创建 Release $TAG"
REL=$(curl -s -X POST -H "Authorization: Bearer ${TOKEN}" -H "Accept: application/vnd.github+json" \
  "https://api.github.com/repos/${REPO}/releases" \
  -d "{\"tag_name\":\"${TAG}\",\"name\":\"AndnuxVM ${TAG}\",\"body\":\"AndnuxVM ${TAG}\\n\\n更新：\\n- 屏幕固定改静默进入，不再弹「应用已固定 / 知道了」系统提示框\\n- 引导手势全自动（开机自动开、检测进系统自动关），全程无提示、无手动开关入口\\n- 大页池内核模块真正安装到 /data/adb/modules，圈内引导设置池并重启\\n- 停止虚拟机二次确认弹窗主题化，防录屏灵动岛误触\\n\\n高通 Gunyah + crosvm 运行 Linux ARM64，详见 README。\",\"draft\":false,\"prerelease\":false}")
UPLOAD_URL=$(echo "$REL" | python3 -c "import sys,json; d=json.load(sys.stdin); print(d.get('upload_url','').split('{')[0])" 2>/dev/null)
if [ -z "$UPLOAD_URL" ]; then
  echo "创建 Release 失败: $(echo "$REL" | head -c 300)"
  exit 1
fi

echo "==> 3/3 上传 APK"
curl -s -X POST -H "Authorization: Bearer ${TOKEN}" -H "Content-Type: application/octet-stream" \
  "${UPLOAD_URL}?name=AndnuxVM-v3.0.2.apk" --data-binary "@${APK}" \
  | python3 -c "import sys,json; d=json.load(sys.stdin); print('APK:', d.get('browser_download_url') or d.get('message'))"

echo "==> 完成: https://github.com/${REPO}/releases/tag/${TAG}"
