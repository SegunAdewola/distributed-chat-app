#!/usr/bin/env bash
# =============================================================================
# 05_setup_metrics_api.sh - Deploy servers with Metrics API
# =============================================================================

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
source "$SCRIPT_DIR/lib/common.sh"

load_config
require_aws_cli
require_config RABBITMQ_PRIVATE_IP CASSANDRA_PRIVATE_IP PEM_KEY
validate_pem

SERVER_JAR="$PROJECT_ROOT/server/target/chatflow-server-0.0.1-SNAPSHOT.jar"
require_jar "$SERVER_JAR" "Server"

REMOTE_HOME="/home/${SSH_USER}"

log_step "05 - Deploying Servers with Metrics API"

if is_phase_done "metrics_api_deployed" && [[ "${1:-}" != "--force" ]]; then
    log_warn "Already done. Use --force to redeploy."; exit 0
fi

ensure_all_servers_running

for NUM in 1 2 3 4; do
    IP_VAR="SERVER_${NUM}_PUBLIC_IP"
    [[ -n "${!IP_VAR:-}" ]] || die "$IP_VAR not set after ensure_all_servers_running"
done

# ── 05a: Deploy to each server ───────────────────────────────────────────────
for NUM in 1 2 3 4; do
    log_step "05a - Deploying Server-${NUM}"
    
    IP_VAR="SERVER_${NUM}_PUBLIC_IP"
    SERVER_IP="${!IP_VAR}"
    
    log_info "Deploying to Server-${NUM} at $SERVER_IP"
    
    remote_exec "$SERVER_IP" "rm -f ~/chatserver.jar ~/server.properties"
    remote_copy "$SERVER_JAR" "$SERVER_IP" "~/chatserver.jar"
    
    cat > /tmp/server.properties << EOF
spring.application.name=chatflow-server
server.port=8080

# RabbitMQ
rabbitmq.host=${RABBITMQ_PRIVATE_IP}
rabbitmq.port=5672
rabbitmq.username=chatflow
rabbitmq.password=${RABBITMQ_PASS}
rabbitmq.exchange=chat.exchange
rabbitmq.channel.pool.size=100
rabbitmq.room.count=20

# Server identity
server.instance.id=server-${NUM}

# Subscription pool
server.subscription.threads=4
server.subscription.prefetch=20

# Circuit breaker
circuit.breaker.failure.threshold=5
circuit.breaker.recovery.timeout.ms=10000

# Cassandra for Metrics API
cassandra.contact-points=${CASSANDRA_PRIVATE_IP}
cassandra.port=9042
cassandra.local-datacenter=datacenter1
cassandra.keyspace=chatflow
EOF

    remote_copy "/tmp/server.properties" "$SERVER_IP" "~/server.properties"
    rm /tmp/server.properties
    
    # Kill existing (bracket trick prevents pkill matching SSH session)
    remote_exec "$SERVER_IP" "pkill -f '[c]hatserver.jar' || true; sleep 2"
    
    # Start with ssh -f -n; use absolute paths (~ not expanded by ssh -f -n)
    log_info "Starting Server-${NUM} JAR..."
    ssh -f -n $(_ssh_opts) "${SSH_USER}@${SERVER_IP}" \
        "nohup java -Xms512m -Xmx1024m -jar ${REMOTE_HOME}/chatserver.jar \
            --spring.config.location=file:${REMOTE_HOME}/server.properties \
            > ${REMOTE_HOME}/server.log 2>&1 </dev/null &"
    
    sleep 3
    
    wait_for_http "http://${SERVER_IP}:8080/health" "Server-${NUM} /health" 30
    log_info "Server-${NUM} deployed successfully"
done

# ── 05b: Verify Metrics API ──────────────────────────────────────────────────
log_step "05b - Verifying Metrics API endpoints"

log_info "Testing Metrics API on Server-1: $SERVER_1_PUBLIC_IP"

log_info "Testing: GET /api/metrics/analytics/top-rooms"
curl -s "http://${SERVER_1_PUBLIC_IP}:8080/api/metrics/analytics/top-rooms?limit=5" || true

echo ""
log_info "Testing: GET /api/metrics/analytics/top-users"
curl -s "http://${SERVER_1_PUBLIC_IP}:8080/api/metrics/analytics/top-users?limit=5" || true

echo ""

screenshot_prompt \
    "Metrics API Test" \
    "Curl response from GET /api/metrics/analytics/top-rooms (may be empty before test)" \
    "Terminal: curl http://${SERVER_1_PUBLIC_IP}:8080/api/metrics/analytics/top-rooms?limit=10" \
    "metrics-api-test.png"

mark_phase_done "metrics_api_deployed"
success_banner "All 4 servers deployed with Metrics API"
echo "  Server-1 : http://${SERVER_1_PUBLIC_IP}:8080"
echo "  Server-2 : http://${SERVER_2_PUBLIC_IP}:8080"
echo "  Server-3 : http://${SERVER_3_PUBLIC_IP}:8080"
echo "  Server-4 : http://${SERVER_4_PUBLIC_IP}:8080"
echo ""
echo "  Metrics API: http://<any-server>:8080/api/metrics/..."
echo ""
echo "NEXT STEP: bash scripts/06_verify_e2e_persistence.sh"
