#!/usr/bin/env bash
# =============================================================================
# 01_setup_rabbitmq.sh Install and configure RabbitMQ on its EC2 instance
#
# This script will:
#   1. Start the RabbitMQ EC2 instance if stopped (and update IPs in config.env)
#   2. Install Erlang and RabbitMQ
#   3. Create the chatflow user
#   4. Verify the management API is accessible
#
# Usage:
#   bash scripts/01_setup_rabbitmq.sh           # Setup RabbitMQ
#   bash scripts/01_setup_rabbitmq.sh --force   # Re-setup even if already done
# =============================================================================

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "$SCRIPT_DIR/lib/common.sh"
load_config
require_aws_cli
require_config RABBITMQ_INSTANCE_ID PEM_KEY
validate_pem

log_step "01 Setting up RabbitMQ"

if is_phase_done "rabbitmq_setup" && [[ "${1:-}" != "--force" ]]; then
    log_warn "Already done. Use --force to redo."; exit 0
fi

# Ensure RabbitMQ instance is running and update IPs
# NOTE: ensure_rabbitmq_running() exports RABBITMQ_PUBLIC_IP and RABBITMQ_PRIVATE_IP
ensure_rabbitmq_running

# Verify we have the updated IPs (they are now exported variables)
[[ -n "${RABBITMQ_PUBLIC_IP:-}" ]] || die "RABBITMQ_PUBLIC_IP not set after ensure_rabbitmq_running"
[[ -n "${RABBITMQ_PRIVATE_IP:-}" ]] || die "RABBITMQ_PRIVATE_IP not set after ensure_rabbitmq_running"

log_info "RabbitMQ ready - Public IP: $RABBITMQ_PUBLIC_IP, Private IP: $RABBITMQ_PRIVATE_IP"

wait_for_ssh "$RABBITMQ_PUBLIC_IP"

# ── 01a: Install Erlang + RabbitMQ ────────────────────────────────────────────
log_step "01a Installing Erlang + RabbitMQ"

log_info "Copying repo file to instance..."
remote_copy "$SCRIPT_DIR/rabbitmq.repo" "$RABBITMQ_PUBLIC_IP" "~/rabbitmq.repo"

remote_exec "$RABBITMQ_PUBLIC_IP" '
    set -euo pipefail
    echo ">>> Updating packages..."
    sudo dnf update -y -q

    echo ">>> Removing stale repos from previous attempts..."
    sudo rm -f /etc/yum.repos.d/rabbitmq_erlang.repo \
               /etc/yum.repos.d/rabbitmq_erlang-source.repo \
               /etc/yum.repos.d/rabbitmq_rabbitmq-erlang.repo \
               /etc/yum.repos.d/rabbitmq_rabbitmq-server.repo
    sudo dnf clean all

    echo ">>> Installing repo file..."
    sudo mv ~/rabbitmq.repo /etc/yum.repos.d/rabbitmq.repo
    sudo chown root:root /etc/yum.repos.d/rabbitmq.repo

    echo ">>> Importing signing keys..."
    sudo rpm --import https://github.com/rabbitmq/signing-keys/releases/download/3.0/rabbitmq-release-signing-key.asc
    sudo rpm --import https://github.com/rabbitmq/signing-keys/releases/download/3.0/cloudsmith.rabbitmq-erlang.E495BB49CC4BBE5B.key
    sudo rpm --import https://github.com/rabbitmq/signing-keys/releases/download/3.0/cloudsmith.rabbitmq-server.9F4587F226208342.key

    echo ">>> Active repos:"
    sudo dnf repolist

    echo ">>> Installing logrotate, Erlang and RabbitMQ..."
    sudo dnf install -y logrotate
    sudo dnf install -y erlang rabbitmq-server

    sudo systemctl enable rabbitmq-server
    sudo systemctl start rabbitmq-server
    sudo rabbitmq-plugins enable rabbitmq_management
    sudo systemctl restart rabbitmq-server

    echo ">>> Waiting for RabbitMQ to be ready..."
    for i in $(seq 1 15); do
        sudo rabbitmqctl status &>/dev/null && echo "    Ready" && break
        sleep 2; printf "."
    done; echo ""
'

# ── 01b: Create chatflow user ─────────────────────────────────────────────────
log_step "01b Creating chatflow user"
remote_exec "$RABBITMQ_PUBLIC_IP" '
    set -euo pipefail
    if sudo rabbitmqctl list_users | grep -q "^chatflow"; then
        echo "    chatflow user already exists"
    else
        sudo rabbitmqctl add_user chatflow chatflow123
        sudo rabbitmqctl set_user_tags chatflow administrator
        sudo rabbitmqctl set_permissions -p / chatflow ".*" ".*" ".*"
        echo "    chatflow user created"
    fi
    sudo rabbitmqctl list_users | grep -q "^guest" && sudo rabbitmqctl delete_user guest || true
'

# ── 01c: Verify management API ────────────────────────────────────────────────
log_step "01c Verifying management API"
wait_for_http "http://${RABBITMQ_PUBLIC_IP}:15672" "RabbitMQ management UI" 20

RMQ_VER=$(curl -s --max-time 5 \
    "http://${RABBITMQ_PUBLIC_IP}:15672/api/overview" \
    -u "chatflow:chatflow123" | grep -o '"rabbitmq_version":"[^"]*"' | head -1)
log_info "Version: $RMQ_VER"

mark_phase_done "rabbitmq_setup"
success_banner "RabbitMQ setup complete"
echo "  Management UI : http://${RABBITMQ_PUBLIC_IP}:15672"
echo "  Credentials   : chatflow / chatflow123"
echo "  Private IP    : ${RABBITMQ_PRIVATE_IP}  ← servers connect to this"
echo ""
echo "NEXT STEP: bash scripts/02_setup_alb.sh"
