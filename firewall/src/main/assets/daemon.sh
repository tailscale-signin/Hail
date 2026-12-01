#!/system/bin/sh

BASE="${HAIL_FIREWALL_BASE:?Missing Hail daemon identity}"
export HAIL_FIREWALL_PORT="${HAIL_FIREWALL_PORT:?Missing Hail daemon port}"
DEX_PATH="$BASE.dex"
PID_FILE="$BASE.pid"
LOG_FILE="$BASE.log"
TOKEN_FILE="$BASE.token"
export HAIL_FIREWALL_TOKEN_PATH="$TOKEN_FILE"

echo "=== Hail Firewall Daemon Startup ==="
echo "Date: $(date)"
echo "DEX Path: $DEX_PATH"

if [ ! -s "$DEX_PATH" ]; then
    echo "ERROR: $DEX_PATH is missing or empty!"
    ls -la "$DEX_PATH" 2>/dev/null
    exit 1
fi

if [ ! -f "$TOKEN_FILE" ]; then
    echo "ERROR: Token file missing at $TOKEN_FILE"
    exit 1
fi

# Start only: never kill an existing or unverified daemon.
NAME="${BASE##*/}"
PATTERN=$(printf '%s' "$NAME" | sed 's/\./\\./g')
LOCK_DIR="$BASE.setup-lock"
umask 077
[ "$(id -u)" = "2000" ] || exit 1
mkdir "$LOCK_DIR" 2>/dev/null || { echo HAIL_DAEMON_LOCKED; exit 1; }
trap 'rmdir "$LOCK_DIR" 2>/dev/null' EXIT
pgrep -f -x "$PATTERN" >/dev/null 2>&1
case "$?" in
    0) echo HAIL_DAEMON_PRESENT; exit 0 ;;
    1) ;;
    *) echo HAIL_DAEMON_PROCESS_UNKNOWN; exit 1 ;;
esac
touch "$LOG_FILE" || exit 1

echo "Starting app_process..."
nohup env CLASSPATH="$DEX_PATH" /system/bin/app_process /system/bin --nice-name="${BASE##*/}" \
    com.aistra.hail.firewall.daemon.SystemDaemon >> "$LOG_FILE" 2>&1 &

PID=$!
echo "$PID" > "$PID_FILE"
echo "Daemon started with PID $PID"
echo "Logs: $LOG_FILE"

sleep 2

if [ -d "/proc/$PID" ]; then
    echo "SUCCESS: Daemon process is running"
    echo HAIL_DAEMON_START_ACCEPTED
    exit 0
else
    echo "FAILED: Daemon process died"
    echo HAIL_DAEMON_START_FAILED
    exit 1
fi
