#!/usr/bin/env bash
# ============================================================================
# DocSys 开发环境构建脚本
#
# 用途：在新 clone 的 DocSys 仓库上执行，自动完成：
#   1. 初始化其余 git submodule（office-editor / Docs / websocket / sales 等）
#   2. clone / 更新 WebRoot/WEB-INF/lib（DocSys-Lib 仓库，不含 mxsdoc.jar
#      和 driver-bundle，这两个走 Release 安装包渠道）
#   3. 按 manifest 下载二进制制品并放置到位：
#        - mxsdoc.jar                    -> WebRoot/WEB-INF/lib/
#        - driver-bundle jar             -> WebRoot/WEB-INF/lib/
#        - chromium-runtime-<平台>.zip   -> WebRoot/WEB-INF/browsers/（按操作系统自动选择，
#          沿用安装包渠道 ForReleaseBuild/chromium/upload-zips 的现有包，上传时无需改名）
#
# 平台支持：Windows(Git Bash) / macOS(x64, arm64) / Linux(x64, arm64)
# 制品缓存：仓库根目录 .deps-cache/（同名同哈希只下载一次）
# 手动兜底：网络失败时按提示从微云手动下载，放到目标位置后重跑脚本即可
#           （脚本检测到文件已存在且校验通过会自动跳过下载）
#
# 用法：
#   bash scripts/setup-env.sh                # 完整构建
#   bash scripts/setup-env.sh --dry-run      # 只打印将执行的动作，不联网
#   bash scripts/setup-env.sh --force        # 忽略缓存重新下载
#   bash scripts/setup-env.sh --platform mac-arm64   # 手动指定平台
#   bash scripts/setup-env.sh --skip-submodules     # 跳过 submodule 步骤
# ============================================================================

set -u

# ------------------------------------------------------------------ 配置区 --
GITHUB_REPO="RainyGao-GitHub/DocSys"          # Release 制品托管仓库
LIB_GIT="https://gitee.com/RainyGao/DocSys-Lib.git"
LIB_BRANCH="master"

DOCSYS_VERSION="2.02.93"                      # mxsdoc.jar 版本（随发版更新）
DOCSYS_TAG="DocSys_V2.02.93"                  # 对应 GitHub Release tag

PLAYWRIGHT_VERSION="1.65.0"                   # playwright 版本（升级时更新）
PLAYWRIGHT_TAG="playwright-1.65.0"            # driver-bundle + browsers 所在 tag

# 各制品的 SHA-256（强烈建议填写；留空则跳过校验并给出警告）
# 注意：以下为当前待上传文件的哈希，若重新制作包请同步更新
SHA256_MXSDOC="0698068df38c8e073a925bea716464a68ce0017673c2d18ba1ceb9ad8d8e96f2"
SHA256_DRIVER_BUNDLE="e34600216d6128bd37e18b6beeec8b98eaf7b4f4a9646cb759ca72c10a243294"
SHA256_BROWSERS_WIN64="32c76842b7d399409bef7ca5175fe880fe5f490e198facf5523880664c71caac"
SHA256_BROWSERS_LINUX64="a0aeb1132733b93ba54a787102d5b691ae4dd030e641a1ecaa7406b655bff985"
SHA256_BROWSERS_LINUX_ARM64="cbccebfddc1e324ac72bffb0564ea94d584877636eb0608dd7747cbceff7894b"
SHA256_BROWSERS_MAC_X64="dcc823bb71e12ed387795fa2e8d15ccf9687d4cd0b10421228eed1986862d8c7"
SHA256_BROWSERS_MAC_ARM64="d11f8134e2de1442cd06f05acd84155faa5555dfa14d6b6eabad92f2729cbd07"

# GitHub Release 直链的国内加速镜像前缀（可选，按需启用/更换）
# 使用方式：最终 URL = 前缀 + GitHub 原始 URL
MIRRORS=(
  ""
  # "https://mirror.ghproxy.com/"
)

# 网络全部失败时的手动下载渠道（打印提示用）
WEIYUN_MXSDOC_URL="（待填写：微云 mxsdoc.jar 分享链接）"
WEIYUN_PLAYWRIGHT_URL="（待填写：微云 driver-bundle / browsers.zip 分享链接）"

# ------------------------------------------------------------------ 常量 --
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
LIB_DIR="$REPO_ROOT/WebRoot/WEB-INF/lib"
BROWSERS_DIR="$REPO_ROOT/WebRoot/WEB-INF/browsers"
CACHE_DIR="$REPO_ROOT/.deps-cache"
GITHUB_BASE="https://github.com/${GITHUB_REPO}/releases/download"

DRY_RUN=0
FORCE=0
SKIP_SUBMODULES=0
PLATFORM=""

# ------------------------------------------------------------------ 输出 --
if [ -t 1 ]; then
  C_G='\033[32m'; C_Y='\033[33m'; C_R='\033[31m'; C_B='\033[36m'; C_0='\033[0m'
else
  C_G=''; C_Y=''; C_R=''; C_B=''; C_0=''
fi
info()  { printf "${C_B}[INFO]${C_0} %s\n" "$*" >&2; }
ok()    { printf "${C_G}[ OK ]${C_0} %s\n" "$*" >&2; }
warn()  { printf "${C_Y}[WARN]${C_0} %s\n" "$*" >&2; }
die()   { printf "${C_R}[FAIL]${C_0} %s\n" "$*" >&2; exit 1; }

# ------------------------------------------------------------------ 参数 --
while [ $# -gt 0 ]; do
  case "$1" in
    --dry-run)         DRY_RUN=1 ;;
    --force)           FORCE=1 ;;
    --skip-submodules) SKIP_SUBMODULES=1 ;;
    --platform)        shift; PLATFORM="${1:-}" ;;
    -h|--help)         grep '^#' "$0" | sed 's/^# \{0,2\}//'; exit 0 ;;
    *) die "未知参数: $1（--help 查看用法）" ;;
  esac
  shift
done

# ------------------------------------------------------------------ 工具 --
check_tools() {
  command -v git   >/dev/null 2>&1 || die "缺少 git"
  command -v curl  >/dev/null 2>&1 || die "缺少 curl"
}

compute_sha256() { # <file>
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | cut -d' ' -f1
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$1" | cut -d' ' -f1
  else
    return 1
  fi
}

extract_zip() { # <zip> <dest>
  if command -v unzip >/dev/null 2>&1; then
    unzip -q -o "$1" -d "$2"
  elif command -v python >/dev/null 2>&1; then
    python -c "import zipfile,sys; zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])" "$1" "$2"
  elif command -v python3 >/dev/null 2>&1; then
    python3 -c "import zipfile,sys; zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])" "$1" "$2"
  else
    die "缺少解压工具（unzip 或 python），请先安装其一"
  fi
}

# ------------------------------------------------------------------ 平台 --
detect_platform() {
  [ -n "$PLATFORM" ] && { info "使用指定平台: $PLATFORM"; return 0; }
  local os arch
  os="$(uname -s)"
  arch="$(uname -m)"
  case "$os" in
    MINGW*|MSYS*|CYGWIN*)
      case "$arch" in
        x86_64|AMD64) PLATFORM="win64" ;;
        *)            PLATFORM="win-arm64" ;;
      esac ;;
    Darwin)
      case "$arch" in
        arm64) PLATFORM="mac-arm64" ;;
        *)     PLATFORM="mac-x64" ;;
      esac ;;
    Linux)
      case "$arch" in
        aarch64|arm64) PLATFORM="linux-arm64" ;;
        *)             PLATFORM="linux64" ;;
      esac ;;
    *)
      die "无法识别的操作系统: $os（可用 --platform 手动指定: win64/mac-x64/mac-arm64/linux64/linux-arm64）" ;;
  esac
  info "检测到平台: $PLATFORM ($os $arch)"
}

# browsers 运行时包名（沿用安装包渠道 chromium/upload-zips 的现有命名，上传时无需改名）
browsers_asset_name() { # <platform>
  case "$1" in
    win64)        echo "chromium-runtime-win32_x64.zip" ;;
    linux64)      echo "chromium-runtime-linux.zip" ;;
    linux-arm64)  echo "chromium-runtime-linux-arm64.zip" ;;
    mac-x64)      echo "chromium-runtime-mac.zip" ;;
    mac-arm64)    echo "chromium-runtime-mac-arm64.zip" ;;
    *)            die "平台 $1 没有对应的 chromium-runtime 包（请确认已上传）" ;;
  esac
}

platform_sha256_var() { # <platform> -> 输出对应 SHA256 变量名
  case "$1" in
    win64)        echo "SHA256_BROWSERS_WIN64" ;;
    linux64)      echo "SHA256_BROWSERS_LINUX64" ;;
    linux-arm64)  echo "SHA256_BROWSERS_LINUX_ARM64" ;;
    mac-x64)      echo "SHA256_BROWSERS_MAC_X64" ;;
    mac-arm64)    echo "SHA256_BROWSERS_MAC_ARM64" ;;
    *)            echo "" ;;
  esac
}

# --------------------------------------------------------------- 制品下载 --
# verify <file> <sha256-or-empty>
verify_sha256() {
  local file="$1" expect="$2" actual
  [ -z "$expect" ] && { warn "未配置 SHA-256，跳过校验: $(basename "$file")"; return 0; }
  actual="$(compute_sha256 "$file")" || { warn "本机无 sha256 计算工具，跳过校验"; return 0; }
  if [ "$actual" = "$expect" ]; then
    return 0
  fi
  return 1
}

# fetch_artifact <显示名> <基础URL> <sha256> -> 成功时输出缓存文件路径
fetch_artifact() {
  local name="$1" base_url="$2" sha="$3"
  local cache_file="$CACHE_DIR/$(basename "$base_url")"

  # 缓存命中：文件存在且校验通过
  if [ -f "$cache_file" ] && [ $FORCE -eq 0 ]; then
    if verify_sha256 "$cache_file" "$sha"; then
      ok "$name: 缓存命中 $(basename "$base_url")"
      echo "$cache_file"
      return 0
    fi
    warn "$name: 缓存文件校验失败，重新下载"
    rm -f "$cache_file"
  fi

  if [ $DRY_RUN -eq 1 ]; then
    info "[dry-run] 将下载 $name <- $base_url"
    echo "$cache_file"
    return 0
  fi

  mkdir -p "$CACHE_DIR"
  local tmp="$cache_file.part" mirror url tried=0
  for mirror in "${MIRRORS[@]}"; do
    url="${mirror}${base_url}"
    tried=$((tried+1))
    info "$name: 尝试下载 [$tried/${#MIRRORS[@]}] $url"
    rm -f "$tmp"
    if curl -fsSL --retry 3 --retry-delay 2 --connect-timeout 15 -o "$tmp" "$url"; then
      if verify_sha256 "$tmp" "$sha"; then
        mv -f "$tmp" "$cache_file"
        ok "$name: 下载完成 $(basename "$base_url")"
        echo "$cache_file"
        return 0
      fi
      warn "$name: 下载内容 SHA-256 校验失败: $url"
      rm -f "$tmp"
    else
      warn "$name: 下载失败: $url"
    fi
  done

  cat >&2 <<EOF
${C_R}[FAIL]${C_0} $name 自动下载失败，请手动下载后放置：
    手动渠道（微云）: $WEIYUN_PLAYWRIGHT_URL / $WEIYUN_MXSDOC_URL
    官方渠道:         $base_url
    下载后放到缓存:   $cache_file
    或直接放到目标位置后重跑本脚本（已存在且校验通过的文件会自动跳过）
EOF
  return 1
}

# install_jar <显示名> <基础URL> <sha256> <目标路径>
install_jar() {
  local name="$1" url="$2" sha="$3" dest="$4"
  # 手动放置短路：目标文件已存在且校验通过
  if [ -f "$dest" ] && [ $FORCE -eq 0 ]; then
    if verify_sha256 "$dest" "$sha"; then
      ok "$name: 已存在，跳过（$dest）"
      return 0
    fi
    warn "$name: 目标文件校验失败，将重新获取覆盖"
  fi
  local cache_file
  cache_file="$(fetch_artifact "$name" "$url" "$sha")" || return 1
  [ $DRY_RUN -eq 1 ] && { info "[dry-run] 将安装 -> $dest"; return 0; }
  cp -f "$cache_file" "$dest" || die "$name: 复制失败 $cache_file -> $dest"
  ok "$name: 已安装 -> $dest"
}

# --------------------------------------------------------------- 主流程 --
main() {
  cd "$REPO_ROOT" || die "无法进入仓库根目录: $REPO_ROOT"
  # 防呆：脚本必须位于 DocSys 仓库的 scripts/ 下执行，避免在错误位置创建目录
  if [ ! -e "$REPO_ROOT/.git" ] || [ ! -d "$REPO_ROOT/WebRoot" ]; then
    die "当前位置不像 DocSys 仓库根: $REPO_ROOT（请将脚本放在 DocSys 仓库的 scripts/ 目录内运行）"
  fi
  check_tools
  detect_platform

  local browsers_sha_var browsers_sha
  browsers_sha_var="$(platform_sha256_var "$PLATFORM")"
  browsers_sha=""
  [ -n "$browsers_sha_var" ] && browsers_sha="${!browsers_sha_var}"

  echo
  info "========== 步骤 1/4: git submodule =========="
  if [ $SKIP_SUBMODULES -eq 1 ]; then
    info "已跳过（--skip-submodules）"
  elif [ $DRY_RUN -eq 1 ]; then
    info "[dry-run] 将执行 git submodule update --init --recursive"
  else
    git submodule update --init --recursive \
      || die "submodule 初始化失败（网络问题可重试，或用 --skip-submodules 跳过）"
    ok "submodule 就绪: $(git submodule status | wc -l | tr -d ' ') 个"
  fi

  echo
  info "========== 步骤 2/4: DocSys-Lib (WebRoot/WEB-INF/lib) =========="
  if [ -d "$LIB_DIR/.git" ]; then
    info "lib 目录已是 git 仓库，尝试更新..."
    if [ $DRY_RUN -eq 0 ]; then
      git -C "$LIB_DIR" fetch origin 2>/dev/null || warn "lib 仓库 fetch 失败（可继续使用本地版本）"
      local branch
      branch="$(git -C "$LIB_DIR" rev-parse --abbrev-ref HEAD 2>/dev/null || echo "?")"
      if [ "$branch" != "$LIB_BRANCH" ]; then
        git -C "$LIB_DIR" checkout "$LIB_BRANCH" 2>/dev/null \
          || warn "lib 仓库切换分支 $LIB_BRANCH 失败，保持 $branch"
      fi
      if git -C "$LIB_DIR" pull --ff-only origin "$LIB_BRANCH" 2>/dev/null; then
        ok "lib 仓库已更新: $(git -C "$LIB_DIR" log --oneline -1)"
      else
        warn "lib 仓库本地领先或与远端分叉，保留本地状态: $(git -C "$LIB_DIR" log --oneline -1)"
      fi
    fi
  elif [ -d "$LIB_DIR" ] && [ -n "$(ls -A "$LIB_DIR" 2>/dev/null)" ]; then
    warn "lib 目录已存在且非空但不是 git 仓库，跳过 clone（如需重建请手动删除后重跑）"
  else
    if [ $DRY_RUN -eq 1 ]; then
      info "[dry-run] 将 clone $LIB_GIT -> $LIB_DIR"
    else
      git clone -b "$LIB_BRANCH" "$LIB_GIT" "$LIB_DIR" \
        || die "clone DocSys-Lib 失败: $LIB_GIT"
      ok "DocSys-Lib 已 clone: $(git -C "$LIB_DIR" log --oneline -1)"
    fi
  fi

  echo
  info "========== 步骤 3/4: mxsdoc.jar + driver-bundle =========="
  install_jar "mxsdoc.jar" \
    "$GITHUB_BASE/$DOCSYS_TAG/mxsdoc-$DOCSYS_VERSION.jar" \
    "$SHA256_MXSDOC" \
    "$LIB_DIR/mxsdoc.jar" || die "mxsdoc.jar 获取失败（见上方手动下载提示）"

  install_jar "driver-bundle-$PLAYWRIGHT_VERSION.jar" \
    "$GITHUB_BASE/$PLAYWRIGHT_TAG/driver-bundle-$PLAYWRIGHT_VERSION.jar" \
    "$SHA256_DRIVER_BUNDLE" \
    "$LIB_DIR/driver-bundle-$PLAYWRIGHT_VERSION.jar" || die "driver-bundle 获取失败（见上方手动下载提示）"

  echo
  info "========== 步骤 4/4: playwright browsers ($PLATFORM) =========="
  local browsers_zip browsers_url browsers_cache
  browsers_zip="$(browsers_asset_name "$PLATFORM")"
  browsers_url="$GITHUB_BASE/$PLAYWRIGHT_TAG/$browsers_zip"
  browsers_cache="$CACHE_DIR/$browsers_zip"
  local browsers_installed=1

  # 手动放置短路：browsers 目录已有 chromium 内容则跳过
  if [ $FORCE -eq 0 ] && ls "$BROWSERS_DIR"/chromium* >/dev/null 2>&1; then
    ok "browsers 目录已有内容，跳过（强制重建请用 --force）"
    browsers_installed=0
  fi

  if [ $browsers_installed -eq 1 ]; then
    local cache_file
    cache_file="$(fetch_artifact "browsers-$PLATFORM" "$browsers_url" "$browsers_sha")" \
      || die "browsers 包获取失败（见上方手动下载提示）"
    if [ $DRY_RUN -eq 1 ]; then
      info "[dry-run] 将清空并解压 browsers -> $BROWSERS_DIR"
    else
      mkdir -p "$BROWSERS_DIR"
      rm -rf "${BROWSERS_DIR:?}"/* 2>/dev/null
      extract_zip "$cache_file" "$BROWSERS_DIR"
      # 若 zip 内多包了一层目录则上提
      local entries
      entries="$(ls -A "$BROWSERS_DIR" 2>/dev/null)"
      if [ "$(echo "$entries" | wc -l | tr -d ' ')" = "1" ] && [ -d "$BROWSERS_DIR/$entries" ]; then
        mv "$BROWSERS_DIR/$entries"/* "$BROWSERS_DIR/" 2>/dev/null && rmdir "$BROWSERS_DIR/$entries" 2>/dev/null
      fi
      ok "browsers 已解压 -> $BROWSERS_DIR: $(ls "$BROWSERS_DIR" | tr '\n' ' ')"
    fi
  fi

  # ------------------------------------------------------------- 校验汇总 --
  echo
  info "========== 环境校验 =========="
  local fail=0
  check_exists() {
    if ls $1 >/dev/null 2>&1; then
      ok "  $2"
    else
      warn "  缺失: $2 ($1)"
      fail=1
    fi
  }
  check_exists "$LIB_DIR"/*.jar              "lib 目录 jar 文件"
  check_exists "$LIB_DIR"/mxsdoc.jar         "mxsdoc.jar"
  check_exists "$LIB_DIR"/driver-bundle-*.jar "driver-bundle jar"
  check_exists "$BROWSERS_DIR"/chromium*     "chromium 运行时"

  echo
  if [ $fail -eq 0 ]; then
    printf "${C_G}开发环境构建完成！${C_0}\n"
  else
    printf "${C_Y}构建完成但存在缺失项，请按上方提示处理。${C_0}\n"
    exit 1
  fi
}

main "$@"
