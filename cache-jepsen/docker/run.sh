#!/usr/bin/env bash
# Build the fat jars, stand up the Jepsen topology, run one test, and tear down.
# All knobs are environment variables so CI and local use share one entrypoint.
#
#   WORKLOAD=register TIME_LIMIT=120 FAULTS=partition,kill ./run.sh
#
# Results land in cache-jepsen/store (bind-mounted from the control container).
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
repo_root=$(cd "$here/../.." && pwd)
cd "$here"

# BACKEND selects the topology: clustered (3-node RAFT, faults) or ephemeral
# (single SINGLE-mode node, fault-free). It picks the compose file and the
# fault/node defaults; docker compose honours COMPOSE_FILE for every subcommand.
BACKEND=${BACKEND:-clustered}
case "$BACKEND" in
  clustered)
    COMPOSE_FILE=docker-compose.yml
    DEFAULT_NODES=n1,n2,n3
    DEFAULT_FAULTS=partition,kill
    ;;
  ephemeral)
    COMPOSE_FILE=docker-compose-ephemeral.yml
    DEFAULT_NODES=cache
    DEFAULT_FAULTS=''
    ;;
  *)
    echo "ERROR: unknown BACKEND '$BACKEND' (expected clustered or ephemeral)" >&2
    exit 1
    ;;
esac
export COMPOSE_FILE

WORKLOAD=${WORKLOAD:-register}
NODES=${NODES:-$DEFAULT_NODES}
TIME_LIMIT=${TIME_LIMIT:-120}
CONCURRENCY=${CONCURRENCY:-8}
RATE=${RATE:-20}
FAULTS=${FAULTS-$DEFAULT_FAULTS}
# The ephemeral backend is fault-free by construction (a single, non-replicated,
# non-persistent node): never pass faults to it, whatever the caller set.
[ "$BACKEND" = ephemeral ] && FAULTS=''
NEMESIS_INTERVAL=${NEMESIS_INTERVAL:-15}
EXTRA_ARGS=${EXTRA_ARGS:-}

echo "==> Building fat jars"
if [ "${SKIP_BUILD:-0}" != "1" ]; then
  (cd "$repo_root" && ./gradlew --console=plain \
      :cache-cluster:shadowJar \
      :cache-http:http-server-javalin:shadowJar)
fi

echo "==> Ensuring throwaway SSH keypair (gitignored)"
mkdir -p secrets
if [ ! -f secrets/id ]; then
  ssh-keygen -t ed25519 -N '' -f secrets/id -C jepsen >/dev/null
fi

echo "==> Building images and starting topology"
docker compose build
docker compose up -d

echo "==> Waiting for SSH on DB nodes"
IFS=',' read -ra node_arr <<< "$NODES"
for n in "${node_arr[@]}"; do
  ok=0
  for _ in $(seq 1 60); do
    if docker compose exec -T control \
         ssh -o ConnectTimeout=2 -i /secrets/id "root@${n}" true >/dev/null 2>&1; then
      ok=1; break
    fi
    sleep 2
  done
  if [ "$ok" != 1 ]; then
    echo "ERROR: ssh to $n never came up" >&2
    docker compose logs "$n" || true
    [ "${KEEP_UP:-0}" = 1 ] || docker compose down -v
    exit 1
  fi
  echo "    $n reachable"
done

# Hard wall-clock budget for the whole test: the drive window plus time for
# setup, consistency analysis and teardown. A safety net only -- the test exits
# on its own well within this. If analysis ever wedges the JVM (e.g. Knossos at
# its heap ceiling), timeout kills the exec so the job tears down instead of
# hanging until the CI runner's own timeout.
TEST_BUDGET=${TEST_BUDGET:-$(( TIME_LIMIT + ${ANALYSIS_BUDGET:-1800} ))}

echo "==> Running Jepsen test: backend=$BACKEND workload=$WORKLOAD faults=${FAULTS:-<none>} time-limit=${TIME_LIMIT}s (budget ${TEST_BUDGET}s)"
set +e
timeout -k 30 "$TEST_BUDGET" docker compose exec -T control \
  lein run test \
    --backend "$BACKEND" \
    --workload "$WORKLOAD" \
    --nodes "$NODES" \
    --gateway gateway \
    --username root \
    --ssh-private-key /secrets/id \
    --concurrency "$CONCURRENCY" \
    --rate "$RATE" \
    --time-limit "$TIME_LIMIT" \
    --faults "$FAULTS" \
    --nemesis-interval "$NEMESIS_INTERVAL" \
    $EXTRA_ARGS
rc=$?
set -e
if [ "$rc" = 124 ]; then
  echo "ERROR: test exceeded ${TEST_BUDGET}s budget and was killed" >&2
fi

echo "==> Results under $here/store (latest: store/latest)"

if [ "${KEEP_UP:-0}" != "1" ]; then
  echo "==> Tearing down"
  docker compose down -v
fi

exit $rc
