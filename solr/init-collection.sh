#!/usr/bin/env bash
# Uploads the LoserGrid configset to ZooKeeper and creates the shared collection.
# Idempotent: re-running updates the configset and skips collection creation.
set -euo pipefail

SOLR_URL="${SOLR_URL:-http://solr:8983/solr}"
ZK_HOST="${ZK_HOST:-solr:9983}"
NAME="${LOSERGRID_COLLECTION:-losergrid}"
CONF_DIR="$(dirname "$0")/configset/losergrid/conf"

echo "Uploading configset '${NAME}' from ${CONF_DIR} to ${ZK_HOST}"
solr zk upconfig -n "${NAME}" -d "${CONF_DIR}" -z "${ZK_HOST}"

if wget -qO- "${SOLR_URL}/admin/collections?action=LIST&wt=json" | grep -q "\"${NAME}\""; then
  echo "Collection '${NAME}' already exists; reloading"
  wget -qO- "${SOLR_URL}/admin/collections?action=RELOAD&name=${NAME}" > /dev/null
else
  echo "Creating collection '${NAME}'"
  wget -qO- "${SOLR_URL}/admin/collections?action=CREATE&name=${NAME}&numShards=1&replicationFactor=1&router.name=compositeId&collection.configName=${NAME}" > /dev/null
fi
echo "Solr collection '${NAME}' ready"
