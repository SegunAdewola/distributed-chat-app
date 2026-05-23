#!/usr/bin/env bash
# =============================================================================
# 03_setup_cassandra.sh - Provision and configure Cassandra 5.0 on EC2
#
# This script will:
#   1. Ensure security group allows port 9042 (CQL) for VPC-internal traffic
#   2. Provision t3.medium EC2 instance (or reuse existing)
#   3. Install Java 17 + Cassandra 5.0
#   4. Configure cassandra.yaml to listen on private IP (not localhost)
#   5. Start Cassandra and wait for CQL native transport
#   6. Apply schema from database/schema.cql
#   7. Update config.env with instance IDs and IPs
#
# Usage:
#   bash scripts/03_setup_cassandra.sh           # First-time setup
#   bash scripts/03_setup_cassandra.sh --force   # Redo (stops, clears data, reconfigures)
# =============================================================================

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
source "$SCRIPT_DIR/lib/common.sh"

load_config
require_aws_cli
validate_pem

log_step "03 - Setting up Cassandra 5.0"

if is_phase_done "cassandra_setup" && [[ "${1:-}" != "--force" ]]; then
    log_warn "Already done. Use --force to redo."; exit 0
fi

# ── Ensure security group allows port 9042 (CQL) from entire VPC ─────────────
# Consumer is in chatflow-consumer-sg, servers in chatflow-server-sg,
# Cassandra in chatflow-server-sg. Using VPC CIDR covers all instances
# regardless of which SG they belong to.
log_info "Checking security group for Cassandra port 9042..."

SG_ID=$(aws ec2 describe-security-groups --region "$AWS_REGION" \
    --filters "Name=group-name,Values=chatflow-server-sg" \
    --query "SecurityGroups[0].GroupId" --output text)

[[ -n "$SG_ID" && "$SG_ID" != "None" ]] || die "Security group chatflow-server-sg not found"

# Get VPC CIDR for the default VPC
VPC_CIDR=$(aws ec2 describe-vpcs --region "$AWS_REGION" \
    --filters "Name=isDefault,Values=true" \
    --query "Vpcs[0].CidrBlock" --output text)

HAS_9042=$(aws ec2 describe-security-groups --region "$AWS_REGION" \
    --group-ids "$SG_ID" \
    --query "SecurityGroups[0].IpPermissions[?FromPort==\`9042\`] | length(@)" \
    --output text 2>/dev/null || echo "0")

if [[ "$HAS_9042" == "0" ]]; then
    log_info "Adding inbound rule: port 9042 (CQL) from VPC CIDR $VPC_CIDR"
    aws ec2 authorize-security-group-ingress --region "$AWS_REGION" \
        --group-id "$SG_ID" \
        --protocol tcp --port 9042 \
        --cidr "$VPC_CIDR" 2>/dev/null || true
    log_info "Port 9042 rule added"
else
    log_info "Port 9042 already open in security group"
fi

# ── Provision EC2 instance if needed ──────────────────────────────────────────
if [[ -z "${CASSANDRA_INSTANCE_ID:-}" ]]; then
    VPC_ID=$(aws ec2 describe-vpcs --region "$AWS_REGION" --filters "Name=isDefault,Values=true" --query "Vpcs[0].VpcId" --output text)
    SUBNET_ID=$(aws ec2 describe-subnets --region "$AWS_REGION" --filters "Name=vpc-id,Values=${VPC_ID}" --query "Subnets[0].SubnetId" --output text)

    CASSANDRA_INSTANCE_ID=$(aws ec2 run-instances --region "$AWS_REGION" \
        --image-id "$(aws ec2 describe-images --region "$AWS_REGION" --owners amazon \
            --filters "Name=name,Values=al2023-ami-2023*-x86_64" \
            --query "sort_by(Images,&CreationDate)[-1].ImageId" --output text)" \
        --instance-type "t3.medium" \
        --key-name "$PEM_KEY_NAME" \
        --security-group-ids "$SG_ID" \
        --subnet-id "$SUBNET_ID" \
        --associate-public-ip-address \
        --tag-specifications "ResourceType=instance,Tags=[{Key=Name,Value=chatflow-cassandra}]" \
        --query "Instances[0].InstanceId" --output text)

    write_config "CASSANDRA_INSTANCE_ID" "$CASSANDRA_INSTANCE_ID"
    export CASSANDRA_INSTANCE_ID
    aws ec2 wait instance-running --region "$AWS_REGION" --instance-ids "$CASSANDRA_INSTANCE_ID"
    sleep 20
fi

ensure_instance_running "$CASSANDRA_INSTANCE_ID" "Cassandra" "CASSANDRA_PUBLIC_IP" "CASSANDRA_PRIVATE_IP"
wait_for_ssh "$CASSANDRA_PUBLIC_IP"

# ── Install Java 17 ──────────────────────────────────────────────────────────
remote_exec "$CASSANDRA_PUBLIC_IP" 'sudo dnf install -y java-17-amazon-corretto-headless'

# ── Install Cassandra 5.0 ────────────────────────────────────────────────────
remote_exec "$CASSANDRA_PUBLIC_IP" '
    cat << EOF | sudo tee /etc/yum.repos.d/cassandra.repo
[cassandra]
name=Apache Cassandra
baseurl=https://redhat.cassandra.apache.org/50x/
gpgcheck=1
repo_gpgcheck=1
gpgkey=https://downloads.apache.org/cassandra/KEYS
EOF
    sudo rpm --import https://downloads.apache.org/cassandra/KEYS
    sudo dnf install -y cassandra

    # Fix cqlsh Python path for AL2023
    PYVER=$(python3 --version | grep -oE "3\.[0-9]+" | head -1)
    sudo mkdir -p /usr/lib/python${PYVER}/site-packages
    echo "/usr/lib/python3.6/site-packages/" | sudo tee /usr/lib/python${PYVER}/site-packages/cassandra.pth
'

# ── Configure cassandra.yaml to listen on private IP ─────────────────────────
log_info "Configuring cassandra.yaml to bind to private IP..."

remote_exec "$CASSANDRA_PUBLIC_IP" '
    # Stop Cassandra if already running (--force re-run scenario)
    sudo systemctl stop cassandra 2>/dev/null || true
    sleep 3

    # Clear any data from previous runs with wrong config
    sudo rm -rf /var/lib/cassandra/data/* /var/lib/cassandra/commitlog/* \
                /var/lib/cassandra/saved_caches/* /var/lib/cassandra/hints/* 2>/dev/null || true

    # Get private IP via IMDSv2
    TOKEN=$(curl -sX PUT "http://169.254.169.254/latest/api/token" \
        -H "X-aws-ec2-metadata-token-ttl-seconds: 21600")
    PRIV_IP=$(curl -s -H "X-aws-ec2-metadata-token: $TOKEN" \
        http://169.254.169.254/latest/meta-data/local-ipv4)

    echo "Private IP: $PRIV_IP"

    # Find cassandra.yaml (location varies by package)
    YAML=$(find /etc/cassandra -name cassandra.yaml 2>/dev/null | head -1)
    if [[ -z "$YAML" ]]; then
        echo "ERROR: cassandra.yaml not found under /etc/cassandra"
        exit 1
    fi
    echo "Found cassandra.yaml at: $YAML"

    # Restore from backup to get a clean slate (important for --force reruns)
    if [[ -f "${YAML}.bak" ]]; then
        sudo cp "${YAML}.bak" "$YAML"
    else
        sudo cp "$YAML" "${YAML}.bak"
    fi

    # Configure listen_address (inter-node communication)
    sudo sed -i "s/^listen_address:.*/listen_address: $PRIV_IP/" "$YAML"

    # Configure rpc_address (CQL native transport - accept from all interfaces)
    sudo sed -i "s/^rpc_address:.*/rpc_address: 0.0.0.0/" "$YAML"

    # Configure broadcast_rpc_address (what clients are told to connect to)
    if grep -q "^broadcast_rpc_address:" "$YAML"; then
        sudo sed -i "s/^broadcast_rpc_address:.*/broadcast_rpc_address: $PRIV_IP/" "$YAML"
    elif grep -q "^# *broadcast_rpc_address:" "$YAML"; then
        sudo sed -i "s/^# *broadcast_rpc_address:.*/broadcast_rpc_address: $PRIV_IP/" "$YAML"
    else
        echo "broadcast_rpc_address: $PRIV_IP" | sudo tee -a "$YAML" >/dev/null
    fi

    # Update seeds: replace all 127.0.0.1 references (handles both "127.0.0.1" and "127.0.0.1:7000")
    sudo sed -i "s/127\.0\.0\.1/${PRIV_IP}/g" "$YAML"

    # Verify configuration
    echo "=== Cassandra config verification ==="
    grep "^listen_address:" "$YAML"
    grep "^rpc_address:" "$YAML"
    grep "^broadcast_rpc_address:" "$YAML"
    grep "seeds:" "$YAML" | head -1
    echo "=== End verification ==="
'

# ── Start Cassandra and wait for CQL transport ───────────────────────────────
log_info "Starting Cassandra..."

remote_exec "$CASSANDRA_PUBLIC_IP" '
    sudo systemctl enable cassandra
    sudo systemctl start cassandra

    echo "Waiting for Cassandra to become ready (nodetool status)..."
    for i in {1..90}; do
        if nodetool status 2>/dev/null | grep -q "UN"; then
            echo ""
            echo "Cassandra node is UP/NORMAL"
            nodetool status
            break
        fi
        printf "."
        sleep 3
    done
'

# ── Apply schema ─────────────────────────────────────────────────────────────
log_info "Applying Cassandra schema..."

remote_copy "$PROJECT_ROOT/database/schema.cql" "$CASSANDRA_PUBLIC_IP" "~/schema.cql"

remote_exec "$CASSANDRA_PUBLIC_IP" "
    echo 'Waiting for CQL native transport on ${CASSANDRA_PRIVATE_IP}:9042...'
    for i in {1..60}; do
        if cqlsh ${CASSANDRA_PRIVATE_IP} -e 'DESCRIBE KEYSPACES;' &>/dev/null; then
            echo ''
            echo 'CQL native transport ready'
            break
        fi
        printf '.'
        sleep 3
    done

    echo 'Applying schema...'
    cqlsh ${CASSANDRA_PRIVATE_IP} -f ~/schema.cql

    echo ''
    echo '=== Tables in chatflow keyspace ==='
    cqlsh ${CASSANDRA_PRIVATE_IP} -e 'USE chatflow; DESCRIBE TABLES;'
"

screenshot_prompt \
    "Cassandra Schema" \
    "Terminal showing all tables in chatflow keyspace" \
    "Terminal output above" \
    "cassandra-schema-loaded.png"

mark_phase_done "cassandra_setup"
success_banner "Cassandra ready"
echo "  Instance:    $CASSANDRA_INSTANCE_ID"
echo "  Public IP:   $CASSANDRA_PUBLIC_IP"
echo "  Private IP:  $CASSANDRA_PRIVATE_IP"
echo "  CQL:         cqlsh $CASSANDRA_PRIVATE_IP"
echo ""
echo "NEXT: bash scripts/04_deploy_consumer.sh"
