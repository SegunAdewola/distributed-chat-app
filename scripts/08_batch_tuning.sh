#!/usr/bin/env bash
# =============================================================================
# 08_batch_tuning.sh - Test different batch size and flush interval configs
#
# Runs 4 configurations with 100K messages each.
# Uses -Dchatflow.messages=100000 to override the default 500K.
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

REMOTE_HOME="/home/${SSH_USER}"
RESULTS_DIR="$PROJECT_ROOT/results/tuning"
mkdir -p "$RESULTS_DIR"

rm -f "$RESULTS_DIR/tuning-summary.csv"

log_step "08 - Batch Size Tuning Tests"

ensure_consumer_running
[[ -n "${CONSUMER_PUBLIC_IP:-}" ]] || die "CONSUMER_PUBLIC_IP not set"

reload_config

CONFIGS=(
    "100 100"
    "500 500"
    "1000 500"
    "5000 1000"
)

TUNING_MSG_COUNT=100000

update_consumer_config() {
    local batch_size=$1
    local flush_interval=$2
    log_info "Updating consumer config: batch=$batch_size, flush=${flush_interval}ms"
    remote_exec "$CONSUMER_PUBLIC_IP" "
        sed -i 's/^consumer.persistence.batch-size=.*/consumer.persistence.batch-size=${batch_size}/' ~/consumer.properties
        sed -i 's/^consumer.persistence.flush-interval-ms=.*/consumer.persistence.flush-interval-ms=${flush_interval}/' ~/consumer.properties
    "
}

restart_consumer() {
    log_info "Restarting consumer..."
    remote_exec "$CONSUMER_PUBLIC_IP" "pkill -f '[c]hatconsumer.jar' || true; sleep 3"

    ssh -f -n $(_ssh_opts) "${SSH_USER}@${CONSUMER_PUBLIC_IP}" \
        "nohup java -Xms512m -Xmx1024m -jar ${REMOTE_HOME}/chatconsumer.jar \
            --spring.config.location=file:${REMOTE_HOME}/consumer.properties \
            > ${REMOTE_HOME}/consumer.log 2>&1 </dev/null &"

    sleep 3
    wait_for_http "http://${CONSUMER_PUBLIC_IP}:8081/health" "Consumer" 30
}

for i in "${!CONFIGS[@]}"; do
    CONFIG=(${CONFIGS[$i]})
    BATCH_SIZE=${CONFIG[0]}
    FLUSH_INTERVAL=${CONFIG[1]}
    
    log_step "Test $((i+1))/4: batch=$BATCH_SIZE, flush=${FLUSH_INTERVAL}ms"
    
    update_consumer_config "$BATCH_SIZE" "$FLUSH_INTERVAL"
    restart_consumer
    
    TEST_DIR="$RESULTS_DIR/batch-${BATCH_SIZE}-flush-${FLUSH_INTERVAL}"
    mkdir -p "$TEST_DIR"
    
    CLIENT_IP=$(ensure_client_ec2_running)
    
    log_info "Running ${TUNING_MSG_COUNT} message test..."
    
    remote_exec "$CLIENT_IP" "
        java -Dchatflow.messages=${TUNING_MSG_COUNT} -jar ~/chatclient.jar \
            ${ALB_DNS} 80 \
            > ~/client-tuning-${BATCH_SIZE}.log 2>&1
        
        cat ~/client-tuning-${BATCH_SIZE}.log
    " | tee "$TEST_DIR/client-output.txt"
    
    curl -s "http://${CONSUMER_PUBLIC_IP}:8081/health" > "$TEST_DIR/consumer-health.json"
    
    THROUGHPUT=$(grep "Throughput:" "$TEST_DIR/client-output.txt" | grep -oE '[0-9]+\.[0-9]+' | head -1 || echo "0")
    
    log_info "Test complete - throughput: ${THROUGHPUT} msg/s"
    echo "${BATCH_SIZE},${FLUSH_INTERVAL},${THROUGHPUT}" >> "$RESULTS_DIR/tuning-summary.csv"
    
    sleep 5
done

log_step "Generating comparison table"

echo ""
echo "========================================"
echo "BATCH SIZE OPTIMIZATION RESULTS"
echo "========================================"
echo ""
printf "%-12s %-15s %-20s\n" "Batch Size" "Flush (ms)" "Throughput (msg/s)"
echo "------------------------------------------------"

while IFS=, read -r batch flush throughput; do
    printf "%-12s %-15s %-20s\n" "$batch" "$flush" "$throughput"
done < "$RESULTS_DIR/tuning-summary.csv"

echo ""
echo "========================================"

screenshot_prompt \
    "Batch Optimization Table" \
    "Table above comparing all 4 configurations" \
    "Terminal output" \
    "batch-optimization-table.png"

update_consumer_config "1000" "500"
restart_consumer

success_banner "Batch tuning complete!"
