#!/usr/bin/env bash
# =============================================================================
# start_all_instances.sh - Start all ChatFlow EC2 instances
#
# Run this BEFORE deployment scripts if instances are stopped.
#
# Usage:
#   bash scripts/start_all_instances.sh
#   bash scripts/start_all_instances.sh --servers-only   # Just the 4 servers
#   bash scripts/start_all_instances.sh --status         # Check status only
# =============================================================================

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "$SCRIPT_DIR/lib/common.sh"
load_config

AWS_REGION="${AWS_REGION:-us-west-2}"
export AWS_PAGER=""

# Instance IDs from config
ALL_INSTANCES=(
    "$RABBITMQ_INSTANCE_ID"
    "$SERVER_1_INSTANCE_ID"
    "$SERVER_2_INSTANCE_ID"
    "$SERVER_3_INSTANCE_ID"
    "$SERVER_4_INSTANCE_ID"
    "$CONSUMER_INSTANCE_ID"
)

SERVER_INSTANCES=(
    "$SERVER_1_INSTANCE_ID"
    "$SERVER_2_INSTANCE_ID"
    "$SERVER_3_INSTANCE_ID"
    "$SERVER_4_INSTANCE_ID"
)

INSTANCE_NAMES=(
    "RabbitMQ"
    "Server-1"
    "Server-2"
    "Server-3"
    "Server-4"
    "Consumer"
)

# Parse arguments
MODE="all"
for arg in "$@"; do
    case "$arg" in
        --servers-only) MODE="servers" ;;
        --status)       MODE="status" ;;
        --help|-h)
            echo "Usage: $0 [--servers-only|--status]"
            exit 0
            ;;
    esac
done

# Select which instances to operate on
if [[ "$MODE" == "servers" ]]; then
    TARGET_INSTANCES=("${SERVER_INSTANCES[@]}")
    TARGET_NAMES=("Server-1" "Server-2" "Server-3" "Server-4")
else
    TARGET_INSTANCES=("${ALL_INSTANCES[@]}")
    TARGET_NAMES=("${INSTANCE_NAMES[@]}")
fi

# =============================================================================
# Check instance status
# =============================================================================

check_status() {
    log_step "Instance Status"
    
    local all_running=true
    
    for i in "${!ALL_INSTANCES[@]}"; do
        local iid="${ALL_INSTANCES[$i]}"
        local name="${INSTANCE_NAMES[$i]}"
        
        local state
        state=$(aws ec2 describe-instances \
            --region "$AWS_REGION" \
            --instance-ids "$iid" \
            --query 'Reservations[0].Instances[0].State.Name' \
            --output text 2>/dev/null || echo "not-found")
        
        local ip=""
        if [[ "$state" == "running" ]]; then
            ip=$(aws ec2 describe-instances \
                --region "$AWS_REGION" \
                --instance-ids "$iid" \
                --query 'Reservations[0].Instances[0].PublicIpAddress' \
                --output text 2>/dev/null || echo "")
        fi
        
        if [[ "$state" == "running" ]]; then
            echo -e "  ${GREEN}✔${NC} $name: $state ($ip)"
        elif [[ "$state" == "stopped" ]]; then
            echo -e "  ${RED}✗${NC} $name: $state"
            all_running=false
        else
            echo -e "  ${YELLOW}?${NC} $name: $state"
            all_running=false
        fi
    done
    
    echo ""
    if [[ "$all_running" == true ]]; then
        log_info "All instances are running!"
    else
        log_warn "Some instances are stopped. Run: bash scripts/start_all_instances.sh"
    fi
}

if [[ "$MODE" == "status" ]]; then
    check_status
    exit 0
fi

# =============================================================================
# Start instances
# =============================================================================

log_step "Starting EC2 Instances"

# First, check which ones need starting
NEED_START=()
ALREADY_RUNNING=()

for i in "${!TARGET_INSTANCES[@]}"; do
    local iid="${TARGET_INSTANCES[$i]}"
    local name="${TARGET_NAMES[$i]}"
    
    local state
    state=$(aws ec2 describe-instances \
        --region "$AWS_REGION" \
        --instance-ids "$iid" \
        --query 'Reservations[0].Instances[0].State.Name' \
        --output text 2>/dev/null || echo "not-found")
    
    if [[ "$state" == "running" ]]; then
        ALREADY_RUNNING+=("$name")
    elif [[ "$state" == "stopped" ]]; then
        NEED_START+=("$iid")
        log_info "Will start: $name ($iid)"
    else
        log_warn "$name is in state: $state"
    fi
done

if [[ ${#ALREADY_RUNNING[@]} -gt 0 ]]; then
    log_info "Already running: ${ALREADY_RUNNING[*]}"
fi

if [[ ${#NEED_START[@]} -eq 0 ]]; then
    log_info "All target instances are already running!"
    check_status
    exit 0
fi

# Start the stopped instances
log_info "Starting ${#NEED_START[@]} instance(s)..."

aws ec2 start-instances \
    --region "$AWS_REGION" \
    --instance-ids "${NEED_START[@]}" \
    --query 'StartingInstances[*].[InstanceId,CurrentState.Name]' \
    --output table

# Wait for running state
log_info "Waiting for instances to reach 'running' state..."

aws ec2 wait instance-running \
    --region "$AWS_REGION" \
    --instance-ids "${NEED_START[@]}"

log_info "Waiting additional 15s for services to initialize..."
sleep 15

# =============================================================================
# Update config.env with new IPs (they may change after stop/start)
# =============================================================================

log_step "Updating config.env with current IPs"

update_ip() {
    local iid="$1" var="$2"
    local ip
    ip=$(aws ec2 describe-instances \
        --region "$AWS_REGION" \
        --instance-ids "$iid" \
        --query 'Reservations[0].Instances[0].PublicIpAddress' \
        --output text 2>/dev/null)
    
    if [[ -n "$ip" && "$ip" != "None" ]]; then
        write_config "$var" "$ip"
        log_info "  $var = $ip"
    fi
}

update_ip "$RABBITMQ_INSTANCE_ID" "RABBITMQ_PUBLIC_IP"
update_ip "$SERVER_1_INSTANCE_ID" "SERVER_1_PUBLIC_IP"
update_ip "$SERVER_2_INSTANCE_ID" "SERVER_2_PUBLIC_IP"
update_ip "$SERVER_3_INSTANCE_ID" "SERVER_3_PUBLIC_IP"
update_ip "$SERVER_4_INSTANCE_ID" "SERVER_4_PUBLIC_IP"
update_ip "$CONSUMER_INSTANCE_ID" "CONSUMER_PUBLIC_IP"

# Also update private IP for RabbitMQ (servers need this)
RABBITMQ_PRIVATE_IP=$(aws ec2 describe-instances \
    --region "$AWS_REGION" \
    --instance-ids "$RABBITMQ_INSTANCE_ID" \
    --query 'Reservations[0].Instances[0].PrivateIpAddress' \
    --output text 2>/dev/null)
write_config "RABBITMQ_PRIVATE_IP" "$RABBITMQ_PRIVATE_IP"
log_info "  RABBITMQ_PRIVATE_IP = $RABBITMQ_PRIVATE_IP"

# Reload config
source "$SCRIPT_DIR/config.env"

# =============================================================================
# Show final status
# =============================================================================

check_status

success_banner "All instances started and config.env updated"
echo ""
echo "Next: bash scripts/deploy_all.sh"
echo ""
