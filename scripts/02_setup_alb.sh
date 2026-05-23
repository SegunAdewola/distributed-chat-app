#!/usr/bin/env bash
# =============================================================================
# 02_setup_alb.sh Create/verify ALB + Target Group
# Note: Target health checks happen in 05_setup_metrics_api.sh after apps deploy
# =============================================================================

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "$SCRIPT_DIR/lib/common.sh"
load_config
export AWS_PAGER=""
require_aws_cli
require_config AWS_REGION \
    SERVER_1_INSTANCE_ID SERVER_2_INSTANCE_ID \
    SERVER_3_INSTANCE_ID SERVER_4_INSTANCE_ID

log_step "02 Setting up ALB"

if is_phase_done "alb_setup" && [[ "${1:-}" != "--force" ]]; then
    log_warn "ALB already setup. Use --force to redo."
    exit 0
fi

# Ensure all 4 servers are running
ensure_all_servers_running

INSTANCE_IDS=(
    "$SERVER_1_INSTANCE_ID"
    "$SERVER_2_INSTANCE_ID"
    "$SERVER_3_INSTANCE_ID"
    "$SERVER_4_INSTANCE_ID"
)

VPC_ID=$(aws ec2 describe-vpcs \
    --region "$AWS_REGION" --filters "Name=isDefault,Values=true" \
    --query "Vpcs[0].VpcId" --output text)

SUBNET_IDS=$(aws ec2 describe-subnets \
    --region "$AWS_REGION" --filters "Name=vpc-id,Values=${VPC_ID}" \
    --query "Subnets[*].SubnetId" --output text | tr '\t' ' ')

# ── ALB security group ────────────────────────────────────────────────────────
log_step "02a ALB security group"

ALB_SG_ID=$(aws ec2 describe-security-groups \
    --region "$AWS_REGION" \
    --filters "Name=group-name,Values=chatflow-alb-sg" "Name=vpc-id,Values=${VPC_ID}" \
    --query "SecurityGroups[0].GroupId" --output text 2>/dev/null || echo "None")

if [[ "$ALB_SG_ID" == "None" || -z "$ALB_SG_ID" ]]; then
    ALB_SG_ID=$(aws ec2 create-security-group \
        --region "$AWS_REGION" \
        --group-name "chatflow-alb-sg" --description "ChatFlow ALB" \
        --vpc-id "$VPC_ID" --query "GroupId" --output text)
    aws ec2 authorize-security-group-ingress \
        --region "$AWS_REGION" --group-id "$ALB_SG_ID" \
        --protocol tcp --port 80 --cidr 0.0.0.0/0 2>/dev/null || true
    log_info "Created SG: $ALB_SG_ID"
else
    log_info "SG exists: $ALB_SG_ID"
fi

# ── Target group ──────────────────────────────────────────────────────────────
log_step "02b Target group"

TG_ARN=$(aws elbv2 describe-target-groups \
    --region "$AWS_REGION" --names "chatflow-servers" \
    --query "TargetGroups[0].TargetGroupArn" --output text 2>/dev/null || echo "None")

if [[ "$TG_ARN" == "None" || -z "$TG_ARN" ]]; then
    TG_ARN=$(aws elbv2 create-target-group \
        --region "$AWS_REGION" --name "chatflow-servers" \
        --protocol HTTP --port 8080 --vpc-id "$VPC_ID" \
        --health-check-protocol HTTP --health-check-path "/health" \
        --health-check-interval-seconds 30 --health-check-timeout-seconds 5 \
        --healthy-threshold-count 2 --unhealthy-threshold-count 3 \
        --query "TargetGroups[0].TargetGroupArn" --output text)
    log_info "Created target group"
else
    log_info "Target group exists"
fi

aws elbv2 modify-target-group-attributes \
    --region "$AWS_REGION" --target-group-arn "$TG_ARN" \
    --attributes \
        Key=stickiness.enabled,Value=true \
        Key=stickiness.type,Value=lb_cookie \
        Key=stickiness.lb_cookie.duration_seconds,Value=86400 \
    --output text > /dev/null

# ── Register instances ────────────────────────────────────────────────────────
log_step "02c Registering servers with target group"

TARGETS=""; for iid in "${INSTANCE_IDS[@]}"; do TARGETS="$TARGETS Id=$iid"; done
aws elbv2 register-targets --region "$AWS_REGION" \
    --target-group-arn "$TG_ARN" --targets $TARGETS 2>/dev/null || true

# ── Create ALB ────────────────────────────────────────────────────────────────
log_step "02d Creating ALB"

ALB_ARN=$(aws elbv2 describe-load-balancers \
    --region "$AWS_REGION" --names "chatflow-alb" \
    --query "LoadBalancers[0].LoadBalancerArn" --output text 2>/dev/null || echo "None")

if [[ "$ALB_ARN" == "None" || -z "$ALB_ARN" ]]; then
    ALB_ARN=$(aws elbv2 create-load-balancer \
        --region "$AWS_REGION" --name "chatflow-alb" \
        --scheme internet-facing --type application \
        --subnets $SUBNET_IDS --security-groups "$ALB_SG_ID" \
        --query "LoadBalancers[0].LoadBalancerArn" --output text)
    log_info "Created ALB"
else
    log_info "ALB exists"
fi

aws elbv2 modify-load-balancer-attributes \
    --region "$AWS_REGION" --load-balancer-arn "$ALB_ARN" \
    --attributes "Key=idle_timeout.timeout_seconds,Value=3600" \
    --output text > /dev/null

LISTENER_COUNT=$(aws elbv2 describe-listeners \
    --region "$AWS_REGION" --load-balancer-arn "$ALB_ARN" \
    --query "length(Listeners)" --output text)

if [[ "$LISTENER_COUNT" == "0" ]]; then
    aws elbv2 create-listener \
        --region "$AWS_REGION" --load-balancer-arn "$ALB_ARN" \
        --protocol HTTP --port 80 \
        --default-actions "Type=forward,TargetGroupArn=${TG_ARN}" > /dev/null
fi

log_info "Waiting for ALB to become active..."
for i in $(seq 1 20); do
    STATUS=$(aws elbv2 describe-load-balancers \
        --region "$AWS_REGION" --load-balancer-arn "$ALB_ARN" \
        --query "LoadBalancers[0].State.Code" --output text)
    [[ "$STATUS" == "active" ]] && break
    printf "."; sleep 10
done; echo ""

ALB_DNS=$(aws elbv2 describe-load-balancers \
    --region "$AWS_REGION" --load-balancer-arn "$ALB_ARN" \
    --query "LoadBalancers[0].DNSName" --output text)

write_config ALB_DNS "$ALB_DNS"
write_config ALB_ARN "$ALB_ARN"
write_config TG_ARN "$TG_ARN"
export ALB_DNS ALB_ARN TG_ARN

mark_phase_done "alb_setup"
success_banner "ALB configured"
echo "  ALB DNS: $ALB_DNS"
echo "  Note: Target health checks will pass after script 05 deploys server apps"
echo ""
echo "NEXT STEP: bash scripts/03_setup_cassandra.sh"
