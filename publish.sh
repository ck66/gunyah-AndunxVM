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
TAG="v3.0.25"
APK="releases/AndnuxVM-v3.0.25.apk"
cd "$(dirname "$0")"

# 无论成功失败，退出时都把 remote 恢复成不带 token 的干净地址
cleanup() {
  git remote set-url origin "https://github.com/${REPO}.git" 2>/dev/null || true
}
trap cleanup EXIT

echo "==> 1/3 推送源码到 $REPO (main)"
git remote set-url origin "https://oauth2:${TOKEN}@github.com/${REPO}.git"
git push -u origin main

echo "==> 2/3 创建 Release $TAG"
BODY="AndnuxVM ${TAG}

本次更新：
- 修复 5G 大页池内存未生效：VM 预设 6144MB > 池 5120MB 会被降档到 2816MB，现统一改为 5120MB；实测 Fedora 45「关于此系统」显示 5.0 GiB 内存
- 大页池配置补全 pool_want_with_cma / cma_movable_lever=hook / boot_acquire=2；启动脚本放宽 MemAvailable 降档条件，池已备且可用大页 >=1024 即判定就绪
- 使用说明按钮移到圈圈下方文字同行左下角，深色模式反白；卡片边框统一中性灰并加粗
- 延续 v3.0.21：换源稳定性修复、QQ 讨论组应用内打开并拉起客户端、启动检测 GitHub 更新 + ROOT 静默安装

高通 Gunyah + crosvm 运行 Linux ARM64，详见 README。"
REL=$(curl -sS -X POST -H "Authorization: Bearer ${TOKEN}" -H "Accept: application/vnd.github+json" \
  "https://api.github.com/repos/${REPO}/releases" \
  -d "$(python3.11 -c "import json,sys; print(json.dumps({'tag_name':sys.argv[1],'name':'AndnuxVM '+sys.argv[1],'body':sys.argv[2],'draft':False,'prerelease':False}))" "$TAG" "$BODY")")
UPLOAD_URL=$(echo "$REL" | python3 -c "import sys,json; d=json.load(sys.stdin); print(d.get('upload_url','').split('{')[0])" 2>/dev/null)
if [ -z "$UPLOAD_URL" ]; then
  echo "创建 Release 失败: $(echo "$REL" | head -c 300)"
  exit 1
fi

echo "==> 3/3 上传 APK"
curl -sS -X POST -H "Authorization: Bearer ${TOKEN}" -H "Content-Type: application/octet-stream" \
  "${UPLOAD_URL}?name=AndnuxVM-${TAG#v}.apk" --data-binary "@${APK}" \
  | python3 -c "import sys,json; d=json.load(sys.stdin); print('APK:', d.get('browser_download_url') or d.get('message'))"

echo "==> 完成: https://github.com/${REPO}/releases/tag/${TAG}"
