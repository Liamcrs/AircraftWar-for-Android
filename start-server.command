#!/bin/bash
# Finder starts .command files outside the project directory.
set -eu
cd "$(dirname "$0")"

case "${1:-}" in
    -h|--help)
        echo "用法：./start-server.command [对战端口 [监听地址 [商城端口 [数据库路径]]]]"
        echo "默认：8888 0.0.0.0 8080 data/shop.db（相对路径以 battle-server 为基准）"
        echo "检查：./start-server.command --check"
        exit 0
        ;;
esac

if [[ -z "${JAVA_HOME:-}" ]]; then
    JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
    if [[ ! -x "$JAVA_HOME/bin/javac" ]]; then
        JAVA_HOME=$(/usr/libexec/java_home -v '17+' 2>/dev/null || true)
    fi
fi
if [[ -z "$JAVA_HOME" || ! -x "$JAVA_HOME/bin/java" || ! -x "$JAVA_HOME/bin/javac" ]]; then
    echo "未找到 JDK。请安装 Android Studio 或将 JAVA_HOME 指向 JDK 17 或更高版本。" >&2
    exit 1
fi
export JAVA_HOME

if [[ "${1:-}" == --check ]]; then
    exec /bin/sh ./gradlew --console=plain :battle-server:check
fi

battle=${1:-8888}
host=${2:-0.0.0.0}
shop=${3:-8080}
valid_port() {
    [[ "$1" =~ ^[0-9]{1,5}$ ]] && (( 10#$1 > 0 && 10#$1 <= 65535 ))
}
if (( $# > 4 )) || ! valid_port "$battle" || ! valid_port "$shop" || (( 10#$battle == 10#$shop )); then
    echo "请指定两个不同的端口（1–65535）。运行 ./start-server.command --help 查看参数。" >&2
    exit 2
fi

echo "正在构建对战和商城服务端…"
/bin/sh ./gradlew --console=plain --quiet :battle-server:installDist

cd battle-server
echo "对战端口 ${battle}，商城 HTTP 端口 ${shop}。看到两行 listening 后即可连接，按 Ctrl+C 停止。"
if [[ "$host" == 0.0.0.0 || "$host" == 127.0.0.1 ]]; then
    echo "Android Studio 模拟器填 10.0.2.2。Mac 本机自检 http://127.0.0.1:$shop/api/shop/items"
fi
if [[ "$host" == 0.0.0.0 ]]; then
    echo "真机请选与手机同一局域网的 Mac 地址（仅在可信网络使用）："
    /sbin/ifconfig | awk '/^[^[:space:]]/ {dev=$1} dev ~ /^en[0-9]+:/ && $1=="inet" {print "  " dev, $2}'
else
    echo "仅监听 $host"
fi

# SQLite JDBC loads a native library. Limit native access to the server JVM.
export JAVA_OPTS="${JAVA_OPTS:-} --enable-native-access=ALL-UNNAMED"
exec build/install/battle-server/bin/battle-server "$battle" "$host" "$shop" "${4:-data/shop.db}"
