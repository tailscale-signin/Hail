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

# The shell owns this daemon; only stop our exact process name, never a reused PID.
NAME="${BASE##*/}"
PATTERN=$(printf '%s' "$NAME" | sed 's/\./\\./g')
pkill -f -x "$PATTERN" 2>/dev/null || true
sleep 1

: > "$LOG_FILE"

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
    echo "=== Initial log output ==="
    head -10 "$LOG_FILE"
    exit 0
else
    echo "FAILED: Daemon process died"
    echo "=== Error log ==="
    cat "$LOG_FILE"
    exit 1
fi
