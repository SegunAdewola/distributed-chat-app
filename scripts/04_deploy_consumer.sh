#!/usr/bin/env bash
# =============================================================================
# 04_deploy_consumer.sh - Deploy consumer with Cassandra persistence
#
# This script will:
#   1. Start the consumer EC2 instance if stopped (updates IPs automatically)
#   2. Upload consumer JAR
#   3. Create application.properties with RabbitMQ + Cassandra config
#   4. Start consumer via nohup
#   5. Wait for health check to pass
#
# Usage:
#   bash scripts/04_deploy_consumer.sh           # Deploy consumer
#   bash scripts/04_deploy_consumer.sh --force   # Redeploy even if already done
# =============================================================================

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
source "$SCRIPT_DIR/lib/common.sh"

load_config
require_aws_cli
require_config CONSUMER_INSTANCE_ID RABBITMQ_PRIVATE_IP CASSANDRA_PRIVATE_IP PEM_KEY
validate_pem

CONSUMER_JAR="$PROJECT_ROOT/consumer/target/chatflow-consumer-0.0.1-SNAPSHOT.jar"
require_jar "$CONSUMER_JAR" "Consumer"

REMOTE_HOME="/home/${SSH_USER}"

log_step "04 - Deploying consumer"

if is_phase_done "consumer_deployed" && [[ "${1:-}" != "--force" ]]; then
    log_warn "Already done. Use --force to redeploy."; exit 0
fi

ensure_consumer_running
[[ -n "${CONSUMER_PUBLIC_IP:-}" ]] || die "CONSUMER_PUBLIC_IP not set after ensure_consumer_running"
log_info "Consumer ready - Public IP: $CONSUMER_PUBLIC_IP"
wait_for_ssh "$CONSUMER_PUBLIC_IP"

# ── 04a: Upload JAR ───────────────────────────────────────────────────────────
log_step "04a - Uploading consumer JAR"
remote_exec "$CONSUMER_PUBLIC_IP" "rm -f ~/chatconsumer.jar ~/consumer.properties"
remote_copy "$CONSUMER_JAR" "$CONSUMER_PUBLIC_IP" "~/chatconsumer.jar"
log_info "Consumer JAR uploaded ($(du -m "$CONSUMER_JAR" | cut -f1) MB)"

# ── 04b: Create application.properties ────────────────────────────────────────
log_step "04b - Creating application.properties"

cat > /tmp/consumer.properties << EOF
spring.application.name=chatflow-consumer
server.port=8081

# RabbitMQ
rabbitmq.host=${RABBITMQ_PRIVATE_IP}
rabbitmq.port=5672
rabbitmq.username=chatflow
rabbitmq.password=${RABBITMQ_PASS}
rabbitmq.exchange=chat.exchange
rabbitmq.room.count=20

# Consumer threads
consumer.thread.count=${CONSUMER_THREAD_COUNT:-80}
consumer.prefetch.count=20
consumer.metrics.log.interval.ms=10000

# Cassandra persistence
cassandra.contact-points=${CASSANDRA_PRIVATE_IP}
cassandra.port=9042
cassandra.local-datacenter=datacenter1
cassandra.keyspace=chatflow

# Persistence configuration
consumer.persistence.batch-size=1000
consumer.persistence.flush-interval-ms=500
consumer.persistence.writer-threads=4
consumer.persistence.queue-capacity=10000
EOF

remote_copy "/tmp/consumer.properties" "$CONSUMER_PUBLIC_IP" "~/consumer.properties"
rm /tmp/consumer.properties
log_info "application.properties created with Cassandra config"

# ── 04c: Start consumer ───────────────────────────────────────────────────────
log_step "04c - Starting consumer application"

# Kill existing (bracket trick prevents pkill matching the SSH session)
remote_exec "$CONSUMER_PUBLIC_IP" "pkill -f '[c]hatconsumer.jar' || true; sleep 2"

# Start with ssh -f -n; use absolute paths (~ not expanded by ssh -f -n)
log_info "Starting consumer JAR..."
ssh -f -n $(_ssh_opts) "${SSH_USER}@${CONSUMER_PUBLIC_IP}" \
    "nohup java -Xms512m -Xmx1024m -jar ${REMOTE_HOME}/chatconsumer.jar \
        --spring.config.location=file:${REMOTE_HOME}/consumer.properties \
        > ${REMOTE_HOME}/consumer.log 2>&1 </dev/null &"

sleep 3
log_info "Consumer process launched"

# ── 04d: Wait for health check ────────────────────────────────────────────────
log_step "04d - Waiting for consumer health check"

wait_for_http "http://${CONSUMER_PUBLIC_IP}:8081/health" "Consumer /health" 30
show_health "http://${CONSUMER_PUBLIC_IP}:8081/health" "Consumer"

screenshot_prompt \
    "Consumer Health Check" \
    "JSON response showing persistence metrics, circuit breaker state, batch writer queue" \
    "Terminal: curl http://${CONSUMER_PUBLIC_IP}:8081/health | jq" \
    "consumer-health-with-persistence.png"

mark_phase_done "consumer_deployed"
success_banner "Consumer deployed successfully"
echo "  Public IP    : $CONSUMER_PUBLIC_IP"
echo "  Health URL   : http://${CONSUMER_PUBLIC_IP}:8081/health"
echo "  Logs         : ssh -i $PEM_KEY ec2-user@$CONSUMER_PUBLIC_IP 'tail -f ~/consumer.log'"
echo ""
echo "NEXT STEP: bash scripts/05_setup_metrics_api.sh"
