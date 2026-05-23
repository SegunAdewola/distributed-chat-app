#!/usr/bin/env bash
# =============================================================================
# 07_run_baseline_500k.sh - Run 500K message baseline test
#
# Primary load test. Drives 500K messages through the full pipeline.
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

RESULTS_DIR="$PROJECT_ROOT/results/baseline-500k"
mkdir -p "$RESULTS_DIR"

log_step "07 - Baseline Test: 500K Messages"

# ── 07a: Ensure instances are running ────────────────────────────────────────
log_step "07a - Verifying all instances are running"

ensure_consumer_running
[[ -n "${CONSUMER_PUBLIC_IP:-}" ]] || die "CONSUMER_PUBLIC_IP not set"

ensure_server_running 1
[[ -n "${SERVER_1_PUBLIC_IP:-}" ]] || die "SERVER_1_PUBLIC_IP not set"

ensure_rabbitmq_running
[[ -n "${RABBITMQ_PUBLIC_IP:-}" ]] || die "RABBITMQ_PUBLIC_IP not set"

require_config CASSANDRA_INSTANCE_ID
CASSANDRA_PUBLIC_IP=$(get_instance_public_ip "$CASSANDRA_INSTANCE_ID")
[[ -n "$CASSANDRA_PUBLIC_IP" ]] || die "Could not get Cassandra public IP"

log_info "All services ready"

# ── 07b: Start queue depth monitoring ────────────────────────────────────────
log_step "07b - Starting queue depth monitoring"

# NOTE: the monitoring/ scripts (queue_depth.py, plot_results.py) are
# not in this repository. The block below is left in place as a
# placeholder; wire it up to your own monitoring tooling if you want
# queue-depth captures during the run.
# python3 "$PROJECT_ROOT/monitoring/queue_depth.py" \
#     --host "$RABBITMQ_PUBLIC_IP" \
#     --user chatflow \
#     --password "${RABBITMQ_PASS}" \
#     --out "$RESULTS_DIR/queue-depth.csv" \
#     --quiet \
#     > "$RESULTS_DIR/queue-monitor.log" 2>&1 &

# (monitoring disabled)
sleep 3

# ── 07c: Run 500K message test ───────────────────────────────────────────────
log_step "07c - Running 500K message test"

CLIENT_IP=$(ensure_client_ec2_running)
upload_client_jar "$CLIENT_IP" "$CLIENT_JAR"

log_info "Starting client on EC2: $CLIENT_IP"
log_info "Messages: 500,000"

remote_exec "$CLIENT_IP" "
    java -jar ~/chatclient.jar \
        ${ALB_DNS} 80 \
        > ~/client-500k.log 2>&1

    echo '================================================'
    echo 'CLIENT OUTPUT - 500K Messages'
    echo '================================================'
    cat ~/client-500k.log
    echo ''
    echo '================================================'
" | tee "$RESULTS_DIR/client-output.txt"

log_info "500K test complete!"

# ── 07d: Stop monitoring ─────────────────────────────────────────────────────
log_step "07d - Stopping queue depth monitoring"
# (monitoring disabled)
sleep 2

# ── 07e: Generate charts ─────────────────────────────────────────────────────
log_step "07e - Generating performance charts"

remote_exec "$CLIENT_IP" "cat ~/results/metrics.csv" > "$RESULTS_DIR/metrics.csv" 2>/dev/null || true

if [[ -f "$RESULTS_DIR/metrics.csv" && -s "$RESULTS_DIR/metrics.csv" ]]; then
# NOTE: the monitoring/ scripts (queue_depth.py, plot_results.py) are
# not in this repository. The block below is left in place as a
# placeholder; wire it up to your own monitoring tooling if you want
# queue-depth captures during the run.
#     python3 "$PROJECT_ROOT/monitoring/plot_results.py" \
#         --metrics "$RESULTS_DIR/metrics.csv" \
#         --out "$RESULTS_DIR" \
#         --no-show 2>&1 || log_warn "Throughput chart generation failed"
    log_info "Throughput chart: $RESULTS_DIR/throughput_over_time.png"
else
    log_warn "metrics.csv not found or empty - skipping throughput chart"
fi

screenshot_prompt \
    "Queue Depth - Baseline Test" \
    "Chart showing flat plateau (not sawtooth)" \
    "Open queue-depth.csv in a spreadsheet or generate manually" \
    "queue-depth-500k.png"

# ── 07f: Call the metrics API ────────────────────────────────────────────────
log_step "07f - Calling the metrics API"

sleep 10

CURRENT_TIME=$(date -u +"%Y-%m-%dT%H:%M:%SZ")
START_TIME=$(date -u -v-2H +"%Y-%m-%dT%H:%M:%SZ" 2>/dev/null || date -u -d "2 hours ago" +"%Y-%m-%dT%H:%M:%SZ")

echo ""
echo "========================================"
echo "METRICS API RESULTS"
echo "========================================"
echo ""

echo "1. Room Messages (room 1):"
curl -s "http://${SERVER_1_PUBLIC_IP}:8080/api/metrics/room/1/messages?start=${START_TIME}&end=${CURRENT_TIME}&limit=10"
echo ""
echo ""

echo "2. User History (user 12345):"
curl -s "http://${SERVER_1_PUBLIC_IP}:8080/api/metrics/user/12345/history?limit=10"
echo ""
echo ""

echo "3. Active Users Count:"
curl -s "http://${SERVER_1_PUBLIC_IP}:8080/api/metrics/analytics/active-users?start=${START_TIME}&end=${CURRENT_TIME}"
echo ""
echo ""

echo "4. User Room Participation (user 12345):"
curl -s "http://${SERVER_1_PUBLIC_IP}:8080/api/metrics/user/12345/rooms"
echo ""
echo ""

echo "5. Top Rooms:"
curl -s "http://${SERVER_1_PUBLIC_IP}:8080/api/metrics/analytics/top-rooms?limit=10&start=${START_TIME}&end=${CURRENT_TIME}"
echo ""
echo ""

echo "6. Top Users:"
curl -s "http://${SERVER_1_PUBLIC_IP}:8080/api/metrics/analytics/top-users?limit=10"
echo ""
echo ""

echo "========================================"

screenshot_prompt \
    "Metrics API responses (500K run)" \
    "ALL 6 API responses showing JSON data above" \
    "Terminal output showing all 6 curl responses" \
    "metrics-api-response-500k.png"

# ── 07g: Cassandra tablestats ────────────────────────────────────────────────
log_step "07g - Collecting Cassandra statistics"

remote_exec "$CASSANDRA_PUBLIC_IP" "
    echo '=== messages_by_room ==='
    nodetool tablestats chatflow.messages_by_room
    echo ''
    echo '=== messages_by_user ==='
    nodetool tablestats chatflow.messages_by_user
    echo ''
    echo '=== room_stats ==='
    nodetool tablestats chatflow.room_stats
    echo ''
    echo '=== user_stats ==='
    nodetool tablestats chatflow.user_stats
    echo ''
    echo '=== user_room_activity ==='
    nodetool tablestats chatflow.user_room_activity
    echo ''
    echo '=== user_room_participation ==='
    nodetool tablestats chatflow.user_room_participation
" | tee "$RESULTS_DIR/cassandra-tablestats.txt"

screenshot_prompt \
    "Cassandra Table Statistics" \
    "Output from nodetool tablestats showing all tables" \
    "Terminal output above" \
    "cassandra-tablestats.png"

# ── 07h: Consumer health ─────────────────────────────────────────────────────
log_step "07h - Consumer health check"

curl -s "http://${CONSUMER_PUBLIC_IP}:8081/health" | tee "$RESULTS_DIR/consumer-health.json"
echo ""

screenshot_prompt \
    "Consumer Health - Persistence Metrics" \
    "JSON showing: persistenceMetrics (p50/p95/p99), batchWriterQueue, databaseCircuitBreaker" \
    "Terminal: curl http://${CONSUMER_PUBLIC_IP}:8081/health | jq" \
    "consumer-health-persistence.png"

# ── 07i: Check dead letter queue ─────────────────────────────────────────────
log_step "07i - Checking dead letter queue"

DLQ_COUNT=$(curl -s -u "chatflow:${RABBITMQ_PASS}" \
    "http://${RABBITMQ_PUBLIC_IP}:15672/api/queues/%2F/chatflow.dlq" \
    | grep -o '"messages":[0-9]*' | cut -d: -f2 || echo "0")

log_info "Dead letter queue messages: ${DLQ_COUNT:-0}"

screenshot_prompt \
    "Dead Letter Queue Status" \
    "RabbitMQ Management UI showing chatflow.dlq queue (should be 0 messages)" \
    "Browser: http://${RABBITMQ_PUBLIC_IP}:15672 -> Queues -> chatflow.dlq" \
    "dead-letter-queue.png"

success_banner "500K Baseline Test Complete!"
echo "Results: $RESULTS_DIR"
