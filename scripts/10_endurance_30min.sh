#!/usr/bin/env bash
# =============================================================================
# 10_endurance_30min.sh - Run 30-minute sustained load test
# =============================================================================

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
source "$SCRIPT_DIR/lib/common.sh"

load_config
require_aws_cli
require_config ALB_DNS CONSUMER_INSTANCE_ID
validate_pem

CLIENT_JAR="$PROJECT_ROOT/client/target/chatflow-client-0.0.1-SNAPSHOT.jar"
require_jar "$CLIENT_JAR" "Client"

RESULTS_DIR="$PROJECT_ROOT/results/endurance-30min"
mkdir -p "$RESULTS_DIR"

log_step "10 - Endurance Test: 30 Minutes"

ensure_consumer_running
[[ -n "${CONSUMER_PUBLIC_IP:-}" ]] || die "CONSUMER_PUBLIC_IP not set"

ensure_rabbitmq_running
[[ -n "${RABBITMQ_PUBLIC_IP:-}" ]] || die "RABBITMQ_PUBLIC_IP not set"

log_step "10a - Calculating target rate"

MAX_THROUGHPUT=7000
DURATION_SECONDS=1800
TARGET_RATE=$(( MAX_THROUGHPUT * 80 / 100 ))
TOTAL_MESSAGES=$(( TARGET_RATE * DURATION_SECONDS ))

log_info "Target rate (80%): ${TARGET_RATE} msg/s"
log_info "Duration: 30 minutes"
log_info "Total messages: ${TOTAL_MESSAGES}"

echo ""
read -rp "Press Enter to start 30-minute endurance test (or Ctrl+C to cancel)..."
echo ""

log_step "10b - Starting long-term monitoring"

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

log_step "10c - Running 30-minute sustained load"

CLIENT_IP=$(ensure_client_ec2_running)
upload_client_jar "$CLIENT_IP" "$CLIENT_JAR"

START_TIME=$(date +%s)

remote_exec "$CLIENT_IP" "
    > ~/client-endurance.log
    END_TIME=\$(( \$(date +%s) + ${DURATION_SECONDS} ))
    RUN=1
    while [[ \$(date +%s) -lt \$END_TIME ]]; do
        echo \"=== Run \$RUN started at \$(date) ===\" >> ~/client-endurance.log
        java -jar ~/chatclient.jar ${ALB_DNS} 80 stress >> ~/client-endurance.log 2>&1
        echo \"=== Run \$RUN complete at \$(date) ===\" >> ~/client-endurance.log
        RUN=\$((RUN + 1))
    done
    echo \"=== Endurance complete: \$((RUN - 1)) runs total ===\" >> ~/client-endurance.log
    cat ~/client-endurance.log
" | tee "$RESULTS_DIR/client-output.txt"

END_TIME=$(date +%s)
ACTUAL_RUNTIME=$((END_TIME - START_TIME))

# (monitoring disabled)

log_step "10d - Analyzing system stability"

curl -s "http://${CONSUMER_PUBLIC_IP}:8081/health" > "$RESULTS_DIR/consumer-health-final.json"

FINAL_PROCESSED=$(grep -o '"totalProcessed":[0-9]*' "$RESULTS_DIR/consumer-health-final.json" | cut -d: -f2 || echo "N/A")
FINAL_THROUGHPUT=$(grep -o '"avgThroughput":"[^"]*"' "$RESULTS_DIR/consumer-health-final.json" | cut -d'"' -f4 || echo "N/A")

echo ""
echo "========================================"
echo "ENDURANCE TEST SUMMARY"
echo "========================================"
echo "Duration: ${ACTUAL_RUNTIME}s (target: ${DURATION_SECONDS}s)"
echo "Runs completed: $(grep -c 'Endurance complete\|Run [0-9]* complete' "$RESULTS_DIR/client-output.txt" 2>/dev/null || echo 'N/A')"
echo "Throughput: ${FINAL_THROUGHPUT}"
echo "========================================"

screenshot_prompt \
    "Endurance Test - 30 Minute Throughput" \
    "Graph showing flat throughput over 30 minutes" \
    "CloudWatch -> Custom Metrics -> Consumer throughput" \
    "endurance-test-throughput.png"

success_banner "30-Minute Endurance Test Complete!"
