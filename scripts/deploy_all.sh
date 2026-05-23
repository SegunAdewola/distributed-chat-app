#!/usr/bin/env bash
# =============================================================================
# deploy_all.sh - Sequential deployment of all ChatFlow components
#
# Runs all setup scripts in order:
#   01_setup_rabbitmq.sh       
#   02_setup_alb.sh            
#   03_setup_cassandra.sh      (database)
#   04_deploy_consumer.sh   (consumer with persistence)
#   05_setup_metrics_api.sh    (servers with analytics)
#   06_verify_e2e_persistence.sh (smoke test)
#
# Usage:
#   bash scripts/deploy_all.sh
#   bash scripts/deploy_all.sh --skip-screenshots  (no screenshot prompts)
# =============================================================================

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "$SCRIPT_DIR/lib/common.sh"

[[ "${1:-}" == "--skip-screenshots" ]] && export SKIP_SCREENSHOTS=1

log_step "=== ChatFlow full deployment ==="
echo ""
echo "This will deploy:"
echo "  1. RabbitMQ (if not already running)"
echo "  2. ALB (if not already configured)"
echo "  3. Cassandra database"
echo "  4. Consumer with persistence layer"
echo "  5. Servers with Metrics API"
echo "  6. E2E verification test (1K messages)"
echo ""
echo "Estimated time: 30-40 minutes"
echo ""
echo "Prerequisites:"
echo "  - All JARs built (mvn clean package on all 3 projects)"
echo "  - AWS CLI configured with valid credentials"
echo "  - PEM key present: chatflow-server.pem"
echo ""
read -rp "Press Enter to continue (or Ctrl+C to cancel)..."
echo ""

# Phase 1: RabbitMQ
log_step "Phase 1/6: RabbitMQ Setup"
bash "$SCRIPT_DIR/01_setup_rabbitmq.sh" || die "RabbitMQ setup failed"

# Phase 2: ALB
log_step "Phase 2/6: ALB Setup"
bash "$SCRIPT_DIR/02_setup_alb.sh" || die "ALB setup failed"

# Phase 3: Cassandra
log_step "Phase 3/6: Cassandra Setup"
bash "$SCRIPT_DIR/03_setup_cassandra.sh" || die "Cassandra setup failed"

# Phase 4: Consumer
log_step "Phase 4/6: Consumer deployment"
bash "$SCRIPT_DIR/04_deploy_consumer.sh" || die "Consumer deployment failed"

# Phase 5: Metrics API
log_step "Phase 5/6: Metrics API Setup"
bash "$SCRIPT_DIR/05_setup_metrics_api.sh" || die "Metrics API setup failed"

# Phase 6: E2E Verification
log_step "Phase 6/6: E2E Verification"
bash "$SCRIPT_DIR/06_verify_e2e_persistence.sh" || die "E2E verification failed"

# Summary
success_banner "=== ChatFlow deployment complete ==="
echo ""
echo "Infrastructure Ready:"
echo "  ✓ RabbitMQ running"
echo "  ✓ ALB configured"
echo "  ✓ Cassandra running with schema loaded"
echo "  ✓ Consumer running with persistence enabled"
echo "  ✓ All 4 servers running with Metrics API"
echo "  ✓ E2E test passed (1K messages persisted)"
echo ""
echo "Verification:"
reload_config
echo "  RabbitMQ:   http://${RABBITMQ_PUBLIC_IP}:15672 (see scripts/config.env for credentials)"
echo "  Cassandra:  ssh -i chatflow-server.pem ec2-user@${CASSANDRA_PUBLIC_IP}"
echo "  Consumer:   http://${CONSUMER_PUBLIC_IP}:8081/health"
echo "  Servers:    http://${ALB_DNS}:80/health"
echo "  Metrics:    http://${SERVER_1_PUBLIC_IP}:8080/api/metrics/analytics/top-rooms?limit=10"
echo ""
echo "Next Steps:"
echo "  1. bash scripts/07_run_baseline_500k.sh  (main test - collects most screenshots)"
echo "  2. bash scripts/08_batch_tuning.sh       (optional - batch size optimization)"
echo "  3. bash scripts/09_stress_test_1m.sh     (optional - stress test)"
echo "  4. bash scripts/10_endurance_30min.sh    (optional - endurance test)"
echo ""
