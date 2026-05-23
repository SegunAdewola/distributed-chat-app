#!/bin/bash
# =============================================================================
# Redis setup
# =============================================================================
# Installs Redis on the RabbitMQ EC2 instance (co-located to save costs).
# Redis is used as a caching layer for the Metrics API.
#
# Usage:
#   bash scripts/setup_redis.sh
# =============================================================================

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
source "$SCRIPT_DIR/config.env"

REDIS_HOST="$RABBITMQ_PUBLIC_IP"
REDIS_PRIVATE_IP="$RABBITMQ_PRIVATE_IP"

echo "============================================================"
echo "REDIS SETUP - Installing on RabbitMQ instance ($REDIS_HOST)"
echo "============================================================"

SSH_CMD="ssh -i $PEM_KEY -o StrictHostKeyChecking=no $SSH_USER@$REDIS_HOST"

# Install Redis
echo "[1/5] Installing Redis..."
$SSH_CMD "sudo dnf install -y redis6 2>/dev/null || sudo dnf install -y redis 2>/dev/null || echo 'Redis already installed'"

# Find or create config file
echo "[2/5] Finding Redis config..."
$SSH_CMD "
    # Check known paths
    REDIS_CONF=''
    for path in /etc/redis6/redis6.conf /etc/redis6.conf /etc/redis/redis.conf /etc/redis.conf; do
        if [ -f \"\$path\" ]; then
            REDIS_CONF=\"\$path\"
            break
        fi
    done

    # If no config exists, find where redis6-server expects it
    if [ -z \"\$REDIS_CONF\" ]; then
        echo 'No config file found. Checking redis6-server defaults...'
        # Check if redis6-server binary exists and what config it uses
        REDIS_BIN=\$(which redis6-server 2>/dev/null || which redis-server 2>/dev/null || echo '')
        if [ -n \"\$REDIS_BIN\" ]; then
            echo \"Redis binary: \$REDIS_BIN\"
        fi

        # Create config from scratch at the standard redis6 location
        REDIS_CONF='/etc/redis6/redis6.conf'
        sudo mkdir -p /etc/redis6
        echo 'Creating Redis config from scratch at /etc/redis6/redis6.conf'
    fi

    echo \"Using config: \$REDIS_CONF\"
"

echo "[3/5] Writing Redis config..."
$SSH_CMD "
    sudo mkdir -p /etc/redis6
    sudo tee /etc/redis6/redis6.conf > /dev/null << 'REDISCONF'
# ChatFlow Redis Configuration
# Created by setup_redis.sh

# Network
bind 0.0.0.0
port 6379
protected-mode no
tcp-backlog 511
timeout 0
tcp-keepalive 300

# Memory (caching-optimized)
maxmemory 256mb
maxmemory-policy allkeys-lru

# Persistence (disabled for cache-only use)
save \"\"
appendonly no

# Logging
loglevel notice
logfile /var/log/redis6/redis6.log

# General
daemonize no
supervised systemd
dir /var/lib/redis6
REDISCONF

    sudo mkdir -p /var/log/redis6
    sudo mkdir -p /var/lib/redis6
    sudo chown redis:redis /var/log/redis6 /var/lib/redis6 /etc/redis6/redis6.conf 2>/dev/null || true
    echo 'Config written'
"

# Update systemd service to use our config if needed
echo "[4/5] Starting Redis..."
$SSH_CMD "
    # Check if the service file references a config
    SERVICE_FILE=\$(systemctl show redis6 -p FragmentPath 2>/dev/null | cut -d= -f2)
    if [ -n \"\$SERVICE_FILE\" ] && [ -f \"\$SERVICE_FILE\" ]; then
        # Check if ExecStart already has a config flag
        if grep -q 'ExecStart.*redis' \"\$SERVICE_FILE\"; then
            echo \"Service file: \$SERVICE_FILE\"
            grep 'ExecStart' \"\$SERVICE_FILE\"
        fi
    fi

    # Create an override to ensure our config is used
    sudo mkdir -p /etc/systemd/system/redis6.service.d
    sudo tee /etc/systemd/system/redis6.service.d/chatflow.conf > /dev/null << 'OVERRIDE'
[Service]
ExecStart=
ExecStart=/usr/bin/redis6-server /etc/redis6/redis6.conf
OVERRIDE

    sudo systemctl daemon-reload
    sudo systemctl enable redis6
    sudo systemctl restart redis6
    sleep 2
    sudo systemctl status redis6 --no-pager | head -15
"

# Verify
echo ""
echo "[5/5] Verifying Redis..."
PING_RESULT=$($SSH_CMD "redis6-cli ping 2>/dev/null || redis-cli ping 2>/dev/null" || echo "FAILED")
if [ "$PING_RESULT" = "PONG" ]; then
    echo "Redis is running and responding!"
    $SSH_CMD "redis6-cli info server 2>/dev/null | grep -E 'redis_version|tcp_port|config_file' || true"
else
    echo "WARNING: Redis ping returned: $PING_RESULT"
    echo "Check logs: ssh ... 'sudo journalctl -u redis6 --no-pager -n 20'"
fi

echo ""
echo "REDIS_PRIVATE_IP=$REDIS_PRIVATE_IP"
echo ""

# Append to config.env if not already present
if ! grep -q "REDIS_PRIVATE_IP" "$SCRIPT_DIR/config.env"; then
    echo "" >> "$SCRIPT_DIR/config.env"
    echo "# Redis (co-located with RabbitMQ)" >> "$SCRIPT_DIR/config.env"
    echo "REDIS_PRIVATE_IP=\"$REDIS_PRIVATE_IP\"" >> "$SCRIPT_DIR/config.env"
    echo "Updated config.env with REDIS_PRIVATE_IP"
fi

echo ""
echo "============================================================"
echo "REDIS SETUP COMPLETE"
echo "============================================================"
