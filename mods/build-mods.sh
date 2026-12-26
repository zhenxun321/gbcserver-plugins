#!/usr/bin/env sh
set -eu

GRADLE_VERSION="${GRADLE_VERSION:-8.10.2}"
TOOLCHAIN_ROOT="${TOOLCHAIN_ROOT:-$HOME/.gbc-toolchains}"
SCRIPT_DIR="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
REPO_ROOT="$(CDPATH= cd -- "$SCRIPT_DIR/.." && pwd)"
DIST_DIR="$REPO_ROOT/target/dist"
mkdir -p "$DIST_DIR"

# 仅在命令行局部解析或自动拉取 Gradle，绝不修改任何用户/系统环境变量。
if command -v gradle >/dev/null 2>&1; then
  GRADLE_BIN="$(command -v gradle)"
else
  GRADLE_HOME="$TOOLCHAIN_ROOT/gradle-$GRADLE_VERSION"
  GRADLE_BIN="$GRADLE_HOME/bin/gradle"
  if [ ! -x "$GRADLE_BIN" ]; then
    mkdir -p "$TOOLCHAIN_ROOT"
    ZIP_PATH="$TOOLCHAIN_ROOT/gradle-$GRADLE_VERSION-bin.zip"
    DOWNLOAD_URL="https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip"
    echo "未检测到全局 Gradle，正在局部拉取 Gradle $GRADLE_VERSION（不注册系统环境变量）..."
    if command -v curl >/dev/null 2>&1; then
      curl -fsSL "$DOWNLOAD_URL" -o "$ZIP_PATH"
    elif command -v wget >/dev/null 2>&1; then
      wget -qO "$ZIP_PATH" "$DOWNLOAD_URL"
    else
      echo "错误：需要 curl 或 wget 以自动拉取 Gradle。" >&2
      exit 1
    fi
    unzip -q -o "$ZIP_PATH" -d "$TOOLCHAIN_ROOT"
    rm -f "$ZIP_PATH"
  fi
fi

echo "使用 Gradle: $GRADLE_BIN"

for MOD in fabric-1.20.1 fabric-1.21.1 forge-1.20.1 neoforge-1.21.1; do
  echo ""
  echo "========== Building $MOD =========="
  "$GRADLE_BIN" -p "$SCRIPT_DIR/$MOD" --no-daemon build
  JAR_NAME="GBCServerPlugin-0.2.0-$MOD.jar"
  JAR_PATH="$SCRIPT_DIR/$MOD/build/libs/$JAR_NAME"
  if [ ! -f "$JAR_PATH" ]; then
    echo "未找到预期构建产物: $JAR_PATH" >&2
    exit 1
  fi
  cp -f "$JAR_PATH" "$DIST_DIR/$JAR_NAME"
  echo "已输出: $DIST_DIR/$JAR_NAME"
done

echo ""
echo "全部独立版模组发行版构建完成！"
