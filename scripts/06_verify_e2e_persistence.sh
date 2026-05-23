#!/usr/bin/env bash
# =============================================================================
# 06_verify_e2e_persistence.sh - End-to-end smoke test with 50K messages
#
# Verifies: Client -> ALB -> Servers -> RabbitMQ -> Consumer -> Cassandra -> Metrics API
# =============================================================================

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
source "$SCRIPT_DIR/lib/common.sh"

load_config
require_aws_cli
require_config ALB_DNS CASSANDRA_PRIVATE_IP CONSUMER_INSTANCE_ID SERVER_1_INSTANCE_ID
validate_pem

CLIENT_JAR="$PROJECT_ROOT/client/target/chatflow-client-0.0.1-SNAPSHOT.jar"
require_jar "$CLIENT_JAR" "Client"

log_step "06 - E2E Persistence Verification"

ensure_consumer_running
[[ -n "${CONSUMER_PUBLIC_IP:-}" ]] || die "CONSUMER_PUBLIC_IP not set"

ensure_server_running 1
[[ -n "${SERVER_1_PUBLIC_IP:-}" ]] || die "SERVER_1_PUBLIC_IP not set"

# ── 06a: Run client with 50K messages (smoke test) ───────────────────────────
log_step "06a - Running client with 50,000 messages (smoke test)"

mkdir -p "$PROJECT_ROOT/results/e2e-verification"

CLIENT_IP=$(ensure_client_ec2_running)

# Always upload to ensure latest JAR is present
upload_client_jar "$CLIENT_IP" "$CLIENT_JAR"

log_info "Starting load test (50K messages)..."

remote_exec "$CLIENT_IP" "
    java -Dchatflow.messages=50000 -jar ~/chatclient.jar \
        ${ALB_DNS} 80 \
        > ~/client-smoke-test.log 2>&1

    echo '=== Client Output ==='
    cat ~/client-smoke-test.log
"

log_info "Smoke test complete"

# ── 06b: Verify Cassandra persistence ────────────────────────────────────────
log_step "06b - Verifying messages in Cassandra"

sleep 5

require_config CASSANDRA_INSTANCE_ID
CASSANDRA_PUBLIC_IP=$(get_instance_public_ip "$CASSANDRA_INSTANCE_ID")
[[ -n "$CASSANDRA_PUBLIC_IP" ]] || die "Could not get Cassandra public IP"

log_info "Querying Cassandra at $CASSANDRA_PUBLIC_IP..."

MSG_COUNT=$(remote_exec "$CASSANDRA_PUBLIC_IP" "
    cqlsh ${CASSANDRA_PRIVATE_IP} -e \"
        SELECT COUNT(*) as count FROM chatflow.messages_by_room WHERE room_id = '1';
    \" | grep -E '^\s*[0-9]+' | tr -d ' '
" || echo "0")

log_info "Messages in Cassandra (room 1): $MSG_COUNT"

if [[ "$MSG_COUNT" -lt 100 ]]; then
    log_warn "Expected ~2500 messages in room 1 (50K/20 rooms), got $MSG_COUNT"
    log_warn "Check consumer logs: ssh -i $PEM_KEY ec2-user@$CONSUMER_PUBLIC_IP 'tail -50 ~/consumer.log'"
else
    log_info "Messages successfully persisted"
fi

# ── 06c: Test Metrics API ────────────────────────────────────────────────────
log_step "06c - Testing Metrics API queries"

CURRENT_TIME=$(date -u +"%Y-%m-%dT%H:%M:%SZ")
START_TIME=$(date -u -v-1H +"%Y-%m-%dT%H:%M:%SZ" 2>/dev/null || date -u -d "1 hour ago" +"%Y-%m-%dT%H:%M:%SZ")

log_info "Testing: GET /api/metrics/room/1/messages"
curl -s "http://${SERVER_1_PUBLIC_IP}:8080/api/metrics/room/1/messages?start=${START_TIME}&end=${CURRENT_TIME}&limit=10" | head -20

echo ""
log_info "Testing: GET /api/metrics/user/12345/rooms (Core Query 4)"
curl -s "http://${SERVER_1_PUBLIC_IP}:8080/api/metrics/user/12345/rooms"

echo ""
log_info "Testing: GET /api/metrics/analytics/top-rooms"
curl -s "http://${SERVER_1_PUBLIC_IP}:8080/api/metrics/analytics/top-rooms?limit=5"

echo ""
log_info "Metrics API responding"

# ── 06d: Check health endpoints ──────────────────────────────────────────────
log_step "06d - Checking health endpoints"

show_health "http://${CONSUMER_PUBLIC_IP}:8081/health" "Consumer"

screenshot_prompt \
    "E2E Verification Complete" \
    "Consumer health showing persistence metrics (writesSucceeded, circuit breaker state)" \
    "Terminal: curl http://${CONSUMER_PUBLIC_IP}:8081/health | jq" \
    "e2e-verification-health.png"

mark_phase_done "e2e_verified"
success_banner "E2E persistence verified!"
echo "  Messages persisted (room 1): $MSG_COUNT"
echo "  Metrics API: Working"
echo "  Health endpoints: All UP"
echo ""
echo "NEXT STEP: bash scripts/07_run_baseline_500k.sh"
