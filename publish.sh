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
TAG="v3.0.21"
APK="releases/AndnuxVM-v3.0.21.apk"
cd "$(dirname "$0")"

echo "==> 1/3 推送源码到 $REPO (main)"
git remote set-url origin "https://oauth2:${TOKEN}@github.com/${REPO}.git"
git push -u origin main
# 推完把 remote 恢复成不带 token 的干净地址，避免 token 留在 .git/config
git remote set-url origin "https://github.com/${REPO}.git"

echo "==> 2/3 创建 Release $TAG"
BODY="AndnuxVM ${TAG}

更新：
- 修复换源负优化：Ubuntu/Debian 回归官方源、Fedora 改腾讯云，8 线程并发实测全部稳定，解决部分系统下载失败
- 此前改国内镜像触发 CDN 反爬（418/429），已按并发压测结果重新选型
- QQ 讨论组入口移入开发者信息弹窗，应用内网页打开，点加入群聊直接拉起 QQ 客户端
- 每次启动自动检测 GitHub 更新，发现新版本弹窗一键 ROOT 静默安装
- 修复镜像列表空白卡片、VM 状态切换闪屏（慢动画过渡）

高通 Gunyah + crosvm 运行 Linux ARM64，详见 README。"
REL=$(curl -s -X POST -H "Authorization: Bearer ${TOKEN}" -H "Accept: application/vnd.github+json" \
  "https://api.github.com/repos/${REPO}/releases" \
  -d "$(python3.11 -c "import json,sys; print(json.dumps({'tag_name':sys.argv[1],'name':'AndnuxVM '+sys.argv[1],'body':sys.argv[2],'draft':False,'prerelease':False}))" "$TAG" "$BODY")")
UPLOAD_URL=$(echo "$REL" | python3 -c "import sys,json; d=json.load(sys.stdin); print(d.get('upload_url','').split('{')[0])" 2>/dev/null)
if [ -z "$UPLOAD_URL" ]; then
  echo "创建 Release 失败: $(echo "$REL" | head -c 300)"
  exit 1
fi

echo "==> 3/3 上传 APK"
curl -s -X POST -H "Authorization: Bearer ${TOKEN}" -H "Content-Type: application/octet-stream" \
  "${UPLOAD_URL}?name=AndnuxVM-${TAG#v}.apk" --data-binary "@${APK}" \
  | python3 -c "import sys,json; d=json.load(sys.stdin); print('APK:', d.get('browser_download_url') or d.get('message'))"

echo "==> 完成: https://github.com/${REPO}/releases/tag/${TAG}"
