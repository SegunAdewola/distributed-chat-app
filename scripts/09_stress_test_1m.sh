#!/usr/bin/env bash
# =============================================================================
# 09_stress_test_1m.sh - Run 1M message stress test
# =============================================================================

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
source "$SCRIPT_DIR/lib/common.sh"

load_config
require_aws_cli
require_config ALB_DNS CASSANDRA_INSTANCE_ID CONSUMER_INSTANCE_ID
validate_pem

CLIENT_JAR="$PROJECT_ROOT/client/target/chatflow-client-0.0.1-SNAPSHOT.jar"
require_jar "$CLIENT_JAR" "Client"

RESULTS_DIR="$PROJECT_ROOT/results/stress-1m"
mkdir -p "$RESULTS_DIR"

log_step "09 - Stress Test: 1M Messages"

ensure_consumer_running
[[ -n "${CONSUMER_PUBLIC_IP:-}" ]] || die "CONSUMER_PUBLIC_IP not set"

ensure_rabbitmq_running
[[ -n "${RABBITMQ_PUBLIC_IP:-}" ]] || die "RABBITMQ_PUBLIC_IP not set"

CASSANDRA_PUBLIC_IP=$(get_instance_public_ip "$CASSANDRA_INSTANCE_ID")
[[ -n "$CASSANDRA_PUBLIC_IP" ]] || die "Could not get Cassandra public IP"

log_step "09a - Starting monitoring"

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

log_step "09b - Running 1M message stress test"

CLIENT_IP=$(ensure_client_ec2_running)
upload_client_jar "$CLIENT_IP" "$CLIENT_JAR"

log_info "Starting client with stress mode (1M messages)..."

START_TIME=$(date +%s)

remote_exec "$CLIENT_IP" "
    java -jar ~/chatclient.jar \
        ${ALB_DNS} 80 stress \
        > ~/client-1m.log 2>&1

    echo '================================================'
    echo 'STRESS TEST - 1M Messages'
    echo '================================================'
    cat ~/client-1m.log
" | tee "$RESULTS_DIR/client-output.txt"

END_TIME=$(date +%s)
RUNTIME=$((END_TIME - START_TIME))

# (monitoring disabled)

log_step "09c - Collecting performance stats"

remote_exec "$CASSANDRA_PUBLIC_IP" "
    nodetool tablestats chatflow.messages_by_room | grep -E 'Space used|Write Count'
" | tee "$RESULTS_DIR/cassandra-stats.txt"

curl -s "http://${CONSUMER_PUBLIC_IP}:8081/health" > "$RESULTS_DIR/consumer-health.json"

THROUGHPUT=$(grep "Throughput:" "$RESULTS_DIR/client-output.txt" | grep -oE '[0-9]+\.[0-9]+' | head -1 || echo "N/A")

log_info "Stress test complete - Runtime: ${RUNTIME}s, Throughput: ${THROUGHPUT} msg/s"

screenshot_prompt \
    "Stress Test - 1M Messages Output" \
    "Client final output showing throughput, runtime" \
    "Terminal output above" \
    "stress-test-1m-output.png"

success_banner "1M Stress Test Complete!"
echo "Runtime: ${RUNTIME}s"
echo "Throughput: ${THROUGHPUT} msg/s"
