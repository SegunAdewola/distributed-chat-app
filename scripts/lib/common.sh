set -euo pipefail
RED='\033[0;31m'; GREEN='\033[0;32m'; YELLOW='\033[1;33m'
BLUE='\033[0;34m'; CYAN='\033[0;36m'; BOLD='\033[1m'; NC='\033[0m'
MAGENTA='\033[0;35m'

log_step() { echo "" >&2; echo -e "${BOLD}${BLUE}══════  $*  ══════${NC}" >&2; }
log_info()  { echo -e "${GREEN}[INFO]${NC}  $*" >&2; }
log_warn()  { echo -e "${YELLOW}[WARN]${NC}  $*" >&2; }
log_error() { echo -e "${RED}[ERROR]${NC} $*" >&2; }
log_debug() { [[ "${DEBUG:-0}" == "1" ]] && echo -e "${CYAN}[DEBUG]${NC} $*" >&2 || true; }

die() {
    log_error "$*"
    log_error "  → Script: ${BASH_SOURCE[1]:-?}  Line: ${BASH_LINENO[0]:-?}"
    exit 1
}
success_banner() { echo "" >&2; echo -e "${GREEN}${BOLD}✔  $*${NC}" >&2; echo "" >&2; }

# =============================================================================
# screenshot_prompt: pause and remind the user to take a screenshot
# =============================================================================
screenshot_prompt() {
    local title="$1" what="$2" where="$3" filename="$4"
    [[ "${SKIP_SCREENSHOTS:-0}" == "1" ]] && return 0

    echo ""
    echo -e "${BOLD}${MAGENTA}╔══════════════════════════════════════════════════════════╗${NC}"
    echo -e "${BOLD}${MAGENTA}║  📸  SCREENSHOT REQUIRED                                  ║${NC}"
    echo -e "${BOLD}${MAGENTA}╠══════════════════════════════════════════════════════════╣${NC}"
    echo -e "${BOLD}${MAGENTA}║${NC}  ${BOLD}Name:${NC}     $title"
    echo -e "${BOLD}${MAGENTA}║${NC}  ${BOLD}Capture:${NC}  $what"
    echo -e "${BOLD}${MAGENTA}║${NC}  ${BOLD}Where:${NC}    $where"
    echo -e "${BOLD}${MAGENTA}║${NC}  ${BOLD}Save as:${NC}  results/screenshots/$filename"
    echo -e "${BOLD}${MAGENTA}╚══════════════════════════════════════════════════════════╝${NC}"
    echo ""
    read -rp "  Press Enter once you have taken the screenshot..."
    echo ""
}

# =============================================================================
# Config management
# =============================================================================

_get_config_path() {
    # Find scripts directory by walking up from wherever this is sourced
    local dir="${BASH_SOURCE[0]}"
    while [[ ! -f "$dir/config.env" && "$dir" != "/" ]]; do
        dir="$(cd "$(dirname "$dir")/.." && pwd)"
    done
    
    if [[ -f "$dir/config.env" ]]; then
        echo "$dir/config.env"
    else
        # Fallback: assume scripts/config.env relative to caller
        echo "$(cd "$(dirname "${BASH_SOURCE[1]}")/.." 2>/dev/null && pwd)/scripts/config.env"
    fi
}

_create_default_config() {
    local cfg="$1"
    log_info "Creating default config.env (placeholders only)..."
    cat > "$cfg" << 'CFG'
# ChatFlow deployment configuration. Fill in your values before running
# the setup scripts.
AWS_REGION=us-west-2
PEM_KEY=$HOME/chatflow-server.pem
PEM_KEY_NAME=chatflow-server
SSH_USER=ec2-user
SERVER_JAR=server/target/chatflow-server-0.0.1-SNAPSHOT.jar
CONSUMER_JAR=consumer/target/chatflow-consumer-0.0.1-SNAPSHOT.jar
CLIENT_JAR=client/target/chatflow-client-0.0.1-SNAPSHOT.jar
RABBITMQ_USER=chatflow
RABBITMQ_PASS=change-me
CONSUMER_THREAD_COUNT=80
RESULTS_DIR=results
RESULTS_TAG=run1
CFG
    log_info "Default config.env created at: $cfg"
}
load_config() {
    local cfg="$(_get_config_path)"
    [[ -f "$cfg" ]] || _create_default_config "$cfg"
    source "$cfg"
}

reload_config() {
    local cfg="$(_get_config_path)"
    [[ -f "$cfg" ]] || die "Config file not found: $cfg"
    source "$cfg"
}

write_config() {
    local key="$1" value="$2"
    local cfg="$(_get_config_path)"
    
    # Ensure config file exists
    [[ -f "$cfg" ]] || die "Config file not found: $cfg"
    
    # Update or append the key
    if grep -q "^${key}=" "$cfg" 2>/dev/null; then
        # Key exists - update it (try macOS sed first, then Linux)
        if sed -i '' "s|^${key}=.*|${key}=\"${value}\"|" "$cfg" 2>/dev/null; then
            : # macOS sed succeeded
        else
            sed -i "s|^${key}=.*|${key}=\"${value}\"|" "$cfg"
        fi
    else
        # Key doesn't exist - append it
        echo "${key}=\"${value}\"" >> "$cfg"
    fi
    
    # Verify the write succeeded
    if grep -q "^${key}=\"${value}\"" "$cfg"; then
        log_debug "Updated config: ${key}=${value}"
    else
        log_error "Failed to update config: ${key}=${value}"
    fi
}

require_config() {
    local missing=()
    for var in "$@"; do [[ -n "${!var:-}" ]] || missing+=("$var"); done
    if [[ ${#missing[@]} -gt 0 ]]; then
        log_error "Missing in config.env: ${missing[*]}"
        die "Missing required configuration. Check config.env"
    fi
}

validate_pem() {
    local pem="${PEM_KEY:?PEM_KEY not set}"
    [[ -f "$pem" ]] || die "PEM key not found: $pem"
    local perms; perms=$(stat -f "%Lp" "$pem" 2>/dev/null || stat -c "%a" "$pem" 2>/dev/null || echo "?")
    [[ "$perms" == "400" || "$perms" == "600" ]] || { chmod 400 "$pem"; }
    log_info "PEM key OK: $pem"
}

require_jar() {
    local path="$1" name="$2"
    [[ -f "$path" ]] || die "$name JAR not found: $path"
    log_info "$name JAR OK: $path ($(du -m "$path" | cut -f1) MB)"
}

require_aws_cli() {
    command -v aws &>/dev/null || die "AWS CLI not installed."
    aws sts get-caller-identity --region "${AWS_REGION:-us-west-2}" &>/dev/null || \
        die "AWS credentials invalid/expired. Run: aws configure"
    log_info "AWS CLI OK ($(aws --version 2>&1 | head -1))"
}

# =============================================================================
# EC2 Instance Management
# =============================================================================

get_instance_state() {
    local iid="$1"
    aws ec2 describe-instances --region "${AWS_REGION:-us-west-2}" \
        --instance-ids "$iid" \
        --query 'Reservations[0].Instances[0].State.Name' \
        --output text 2>/dev/null || echo "not-found"
}

get_instance_public_ip() {
    local iid="$1"
    aws ec2 describe-instances --region "${AWS_REGION:-us-west-2}" \
        --instance-ids "$iid" \
        --query 'Reservations[0].Instances[0].PublicIpAddress' \
        --output text 2>/dev/null || echo ""
}

get_instance_private_ip() {
    local iid="$1"
    aws ec2 describe-instances --region "${AWS_REGION:-us-west-2}" \
        --instance-ids "$iid" \
        --query 'Reservations[0].Instances[0].PrivateIpAddress' \
        --output text 2>/dev/null || echo ""
}

ensure_instance_running() {
    local iid="$1" name="$2" ip_var="$3" private_ip_var="${4:-}"
    local region="${AWS_REGION:-us-west-2}"
    local state; state=$(get_instance_state "$iid")
    
    case "$state" in
        running) 
            log_info "$name is already running"
            # Still update IPs in case they changed
            ;;
        stopped)
            log_info "$name is stopped, starting..."
            aws ec2 start-instances --region "$region" --instance-ids "$iid" >/dev/null
            local count=0
            while [[ $count -lt 60 ]]; do
                state=$(get_instance_state "$iid")
                [[ "$state" == "running" ]] && break
                printf "." >&2; sleep 3; ((count++))
            done; echo "" >&2
            [[ "$state" != "running" ]] && die "$name failed to start"
            sleep 20
            ;;
        pending)
            aws ec2 wait instance-running --region "$region" --instance-ids "$iid"
            sleep 10
            ;;
        not-found) die "$name not found: $iid" ;;
        *) die "$name in unexpected state: $state" ;;
    esac
    
    # Get fresh IPs and update config
    local new_ip; new_ip=$(get_instance_public_ip "$iid")
    [[ -n "$new_ip" && "$new_ip" != "None" ]] || die "No public IP for $name"
    write_config "$ip_var" "$new_ip"
    log_info "$name public IP: $new_ip"
    
    if [[ -n "$private_ip_var" ]]; then
        local priv_ip; priv_ip=$(get_instance_private_ip "$iid")
        [[ -n "$priv_ip" && "$priv_ip" != "None" ]] && write_config "$private_ip_var" "$priv_ip"
        log_info "$name private IP: $priv_ip"
    fi
    
    # CRITICAL FIX: Export the variables immediately so calling script sees them
    export "${ip_var}=${new_ip}"
    if [[ -n "$private_ip_var" ]]; then
        local priv_ip; priv_ip=$(get_instance_private_ip "$iid")
        export "${private_ip_var}=${priv_ip}"
    fi
}

ensure_rabbitmq_running() {
    require_config RABBITMQ_INSTANCE_ID
    ensure_instance_running "$RABBITMQ_INSTANCE_ID" "RabbitMQ" "RABBITMQ_PUBLIC_IP" "RABBITMQ_PRIVATE_IP"
    # Variables are now exported, no need to reload
}

ensure_server_running() {
    local num="$1"
    local iid_var="SERVER_${num}_INSTANCE_ID"
    require_config "$iid_var"
    ensure_instance_running "${!iid_var}" "Server-${num}" "SERVER_${num}_PUBLIC_IP"
    # Variable is now exported
}

ensure_all_servers_running() {
    log_step "Ensuring all 4 server instances are running"
    for num in 1 2 3 4; do ensure_server_running "$num"; done
    log_info "All 4 servers are running"
}

ensure_consumer_running() {
    require_config CONSUMER_INSTANCE_ID
    ensure_instance_running "$CONSUMER_INSTANCE_ID" "Consumer" "CONSUMER_PUBLIC_IP"
    # Variable is now exported
}

# =============================================================================
# App Health Checking
# =============================================================================

check_app_health() {
    local url="$1"
    local code; code=$(curl -s -o /dev/null -w "%{http_code}" --max-time 5 "$url" 2>/dev/null || echo "000")
    [[ "$code" == "200" ]]
}

ensure_server_app_healthy() {
    local num="$1" project_root="$2"
    local ip_var="SERVER_${num}_PUBLIC_IP"
    local ip="${!ip_var}"
    local url="http://${ip}:8080/health"
    
    check_app_health "$url" && { log_info "Server-${num} app is healthy"; return 0; }
    log_warn "Server-${num} NOT healthy"
    return 0
}

ensure_all_server_apps_healthy() {
    local project_root="$1"
    log_step "Checking all server apps are healthy"
    for num in 1 2 3 4; do ensure_server_app_healthy "$num" "$project_root"; done
}

ensure_consumer_app_healthy() {
    local project_root="$1"
    local url="http://${CONSUMER_PUBLIC_IP}:8081/health"
    check_app_health "$url" && { log_info "Consumer app is healthy"; return 0; }
    log_warn "Consumer NOT healthy"
    return 0
}

# =============================================================================
# Client EC2 management (with auto-recovery)
# =============================================================================

_client_state_file() {
    local cfg_dir; cfg_dir="$(dirname "$(_get_config_path)")"
    echo "$cfg_dir/.client_instance_state"
}

terminate_client_ec2() {
    local state_file; state_file=$(_client_state_file)
    
    if [[ -f "$state_file" ]]; then
        local instance_id; instance_id=$(cat "$state_file")
        log_warn "Terminating stuck client EC2: $instance_id"
        aws ec2 terminate-instances --region "$AWS_REGION" --instance-ids "$instance_id" >/dev/null 2>&1 || true
        rm -f "$state_file"
        log_info "Waiting 30s for termination..."
        sleep 30
    fi
}

provision_client_ec2() {
    local state_file; state_file=$(_client_state_file)
    
    if [[ -f "$state_file" ]]; then
        local existing_id; existing_id=$(cat "$state_file")
        local state; state=$(get_instance_state "$existing_id")
        if [[ "$state" == "running" || "$state" == "stopped" ]]; then
            log_info "Client EC2 exists: $existing_id ($state)"
            return 0
        fi
        log_warn "Client EC2 $existing_id is in state '$state' - cleaning up stale reference"
        rm -f "$state_file"
    fi
    
    log_step "Provisioning fresh client EC2 instance"
    require_config AWS_REGION PEM_KEY_NAME
    
    local vpc_id subnet_id sg_id ami_id
    vpc_id=$(aws ec2 describe-vpcs --region "$AWS_REGION" \
        --filters "Name=isDefault,Values=true" \
        --query "Vpcs[0].VpcId" --output text)
    subnet_id=$(aws ec2 describe-subnets --region "$AWS_REGION" \
        --filters "Name=vpc-id,Values=${vpc_id}" \
        --query "Subnets[0].SubnetId" --output text)
    sg_id=$(aws ec2 describe-security-groups --region "$AWS_REGION" \
        --filters "Name=group-name,Values=chatflow-server-sg" \
        --query "SecurityGroups[0].GroupId" --output text 2>/dev/null || echo "")
    [[ -n "$sg_id" && "$sg_id" != "None" ]] || die "Security group chatflow-server-sg not found"
    
    ami_id=$(aws ec2 describe-images --region "$AWS_REGION" --owners amazon \
        --filters "Name=name,Values=al2023-ami-2023*-x86_64" "Name=state,Values=available" \
        --query "sort_by(Images, &CreationDate)[-1].ImageId" --output text)
    
    log_info "Launching chatflow-client (c5.large)..."
    local instance_id
    instance_id=$(aws ec2 run-instances --region "$AWS_REGION" \
        --image-id "$ami_id" --instance-type "c5.large" \
        --key-name "$PEM_KEY_NAME" --security-group-ids "$sg_id" \
        --subnet-id "$subnet_id" --associate-public-ip-address \
        --tag-specifications "ResourceType=instance,Tags=[{Key=Name,Value=chatflow-client},{Key=Project,Value=chatflow}]" \
        --query "Instances[0].InstanceId" --output text)
    
    echo "$instance_id" > "$state_file"
    log_info "Client launched: $instance_id"
    
    aws ec2 wait instance-running --region "$AWS_REGION" --instance-ids "$instance_id"
    sleep 20
    
    local client_ip; client_ip=$(get_instance_public_ip "$instance_id")
    log_info "Client IP: $client_ip"
    
    success_banner "Client EC2 ready: $instance_id ($client_ip)"
}

try_ssh() {
    local host="$1" timeout_seconds="${2:-90}"
    local elapsed=0
    
    while [[ $elapsed -lt $timeout_seconds ]]; do
        if ssh $(_ssh_opts) -o ConnectTimeout=10 "${SSH_USER}@${host}" "echo ok" &>/dev/null; then
            return 0
        fi
        printf "." >&2
        sleep 10
        elapsed=$((elapsed + 10))
    done
    echo "" >&2
    return 1
}

ensure_client_ec2_running() {
    local state_file; state_file=$(_client_state_file)
    local max_recovery_attempts=2
    local attempt=0
    
    while [[ $attempt -lt $max_recovery_attempts ]]; do
        provision_client_ec2
        
        local instance_id; instance_id=$(cat "$state_file")
        local state; state=$(get_instance_state "$instance_id")
        
        if [[ "$state" == "stopped" ]]; then
            log_info "Client EC2 is stopped, starting..."
            aws ec2 start-instances --region "$AWS_REGION" --instance-ids "$instance_id" >/dev/null
            aws ec2 wait instance-running --region "$AWS_REGION" --instance-ids "$instance_id"
            sleep 20
        fi
        
        local client_ip; client_ip=$(get_instance_public_ip "$instance_id")
        log_info "Client EC2 IP: $client_ip"
        
        log_info "Waiting for SSH on $client_ip (attempt $((attempt+1))/$max_recovery_attempts)..."
        if try_ssh "$client_ip" 90; then
            log_info "SSH ready on $client_ip"
            ssh $(_ssh_opts) "${SSH_USER}@${client_ip}" "which java >/dev/null 2>&1 || sudo dnf install -y java-17-amazon-corretto-headless" >&2
            echo "$client_ip"
            return 0
        fi
        
        ((attempt++))
        
        if [[ $attempt -lt $max_recovery_attempts ]]; then
            log_warn "SSH unreachable, rebooting client EC2..."
            aws ec2 reboot-instances --region "$AWS_REGION" --instance-ids "$instance_id"
            sleep 60
        else
            log_warn "SSH still unreachable, terminating and creating fresh instance..."
            terminate_client_ec2
            attempt=0
        fi
    done
    
    die "Failed to get client EC2 running after multiple recovery attempts"
}

upload_client_jar() {
    local client_ip="$1" client_jar="$2"
    
    log_info "Uploading client JAR to EC2..."
    
    local chunk_dir="/tmp/client_chunks_$$"
    mkdir -p "$chunk_dir"
    split -b 2m "$client_jar" "$chunk_dir/chunk_"
    
    for chunk in "$chunk_dir"/chunk_*; do
        local attempt=1
        while [[ $attempt -le 5 ]]; do
            if scp $(_ssh_opts) -C "$chunk" "${SSH_USER}@${client_ip}:/tmp/$(basename "$chunk")" 2>/dev/null; then
                printf "." >&2
                break
            fi
            sleep 5; ((attempt++))
        done
        [[ $attempt -gt 5 ]] && { rm -rf "$chunk_dir"; die "Failed to upload chunk"; }
    done
    echo "" >&2
    
    ssh $(_ssh_opts) "${SSH_USER}@${client_ip}" "cat /tmp/chunk_* > ~/chatclient.jar && rm -f /tmp/chunk_*"
    rm -rf "$chunk_dir"
    
    log_info "Client JAR uploaded"
}

# =============================================================================
# SSH and remote execution helpers
# =============================================================================

_ssh_opts() {
    echo "-i ${PEM_KEY} -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o ConnectTimeout=30 -o ServerAliveInterval=15 -o ServerAliveCountMax=4 -o LogLevel=ERROR"
}

remote_exec() {
    local host="$1"; shift
    local attempt=1
    while [[ $attempt -le 3 ]]; do
        if ssh $(_ssh_opts) "${SSH_USER}@${host}" "$*"; then return 0; fi
        sleep 5; ((attempt++))
    done
    die "SSH command failed to $host: $*"
}

remote_copy() {
    local src="$1" host="$2" dest="$3"
    local attempt=1
    while [[ $attempt -le 5 ]]; do
        if scp $(_ssh_opts) -C "$src" "${SSH_USER}@${host}:${dest}" 2>/dev/null; then return 0; fi
        sleep 10; ((attempt++))
    done
    die "SCP failed: $src → $host:$dest"
}

wait_for_ssh() {
    local host="$1" max="${2:-30}"
    log_info "Waiting for SSH on $host..."
    local i=1
    while [[ $i -le $max ]]; do
        if ssh $(_ssh_opts) -o ConnectTimeout=10 "${SSH_USER}@${host}" "echo ok" &>/dev/null; then
            log_info "SSH ready on $host"
            sleep 3
            return 0
        fi
        printf "." >&2; sleep 10; ((i++))
    done
    echo "" >&2
    die "SSH not reachable on $host after $((max*10))s."
}

wait_for_http() {
    local url="$1" label="${2:-$url}" max="${3:-30}"
    log_info "Waiting for $label to respond..."
    local i=1
    while [[ $i -le $max ]]; do
        local code; code=$(curl -s -o /dev/null -w "%{http_code}" --max-time 5 "$url" 2>/dev/null || echo "000")
        [[ "$code" == "200" ]] && { log_info "$label is UP (HTTP 200)"; return 0; }
        printf "." >&2; sleep 2; ((i++))
    done
    echo "" >&2
    die "$label did not respond after $((max*2))s."
}

show_health() {
    local url="$1" label="${2:-$url}"
    local resp; resp=$(curl -s --max-time 5 "$url" 2>/dev/null || echo '{"error":"no response"}')
    log_info "$label: $resp"
}

# Phase state tracking
_get_state_file() {
    local cfg_dir; cfg_dir="$(dirname "$(_get_config_path)")"
    echo "$cfg_dir/.deploy_state"
}

mark_phase_done() { 
    local state_file; state_file=$(_get_state_file)
    echo "$1" >> "$state_file"
}

is_phase_done() {
    local state_file; state_file=$(_get_state_file)
    [[ -f "$state_file" ]] && grep -qx "$1" "$state_file"
}

reset_state() {
    local state_file; state_file=$(_get_state_file)
    rm -f "$state_file"
    log_info "Deployment state reset."
}
