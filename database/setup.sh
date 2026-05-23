#!/bin/bash
# =============================================================================
# database/setup.sh - Apply Cassandra schema via cqlsh
# =============================================================================
# Usage:
#   bash database/setup.sh <cassandra-ip>
#
# Example:
#   bash database/setup.sh 172.31.12.205
# =============================================================================

set -euo pipefail

CASSANDRA_HOST=${1:?Usage: setup.sh <cassandra-ip>}
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCHEMA_FILE="$SCRIPT_DIR/schema.cql"

echo "================================================"
echo "ChatFlow A3 - Applying Cassandra Schema"
echo "================================================"
echo "Host: $CASSANDRA_HOST"
echo "Schema: $SCHEMA_FILE"
echo ""

# Check schema file exists
if [[ ! -f "$SCHEMA_FILE" ]]; then
    echo "ERROR: Schema file not found: $SCHEMA_FILE"
    exit 1
fi

# Apply schema
echo "Applying schema..."
cqlsh "$CASSANDRA_HOST" -f "$SCHEMA_FILE"

# Verify
echo ""
echo "Verifying schema..."
cqlsh "$CASSANDRA_HOST" -e "DESCRIBE KEYSPACE chatflow;"

echo ""
echo "✓ Schema applied successfully!"
echo ""
echo "To verify tables:"
echo "  cqlsh $CASSANDRA_HOST"
echo "  > USE chatflow;"
echo "  > DESCRIBE TABLES;"
