#!/usr/bin/env bash
# Inject failures between transaction-service and account-service via Toxiproxy.
#   ./scripts/chaos.sh slow [ms]   add latency (default 3000ms) -> timeouts, slow-call breaker trips
#   ./scripts/chaos.sh down        cut the connection           -> connection errors, breaker opens
#   ./scripts/chaos.sh reset       remove all faults
#   ./scripts/chaos.sh status      show breaker state, metrics and active faults
set -euo pipefail
T=${TOXIPROXY:-http://localhost:8474}
TX=${TX_SERVICE:-http://localhost:8083}
P=account-service

case "${1:-status}" in
  slow)
    curl -sf -XPOST "$T/proxies/$P/toxics" -H 'Content-Type: application/json' \
      -d "{\"name\":\"latency\",\"type\":\"latency\",\"stream\":\"downstream\",\"attributes\":{\"latency\":${2:-3000}}}" >/dev/null
    echo "account-service now responds ${2:-3000}ms slower" ;;
  down)
    curl -sf -XPOST "$T/proxies/$P" -H 'Content-Type: application/json' -d '{"enabled":false}' >/dev/null
    echo "account-service unreachable from transaction-service" ;;
  reset)
    curl -sf -XPOST "$T/reset" >/dev/null
    echo "all faults removed" ;;
  status)
    echo "-- circuit breaker"
    curl -sf "$TX/actuator/circuitbreakers" | jq '.circuitBreakers.accountService | {state, failureRate, slowCallRate, bufferedCalls, notPermittedCalls}'
    echo "-- active faults"
    curl -sf "$T/proxies/$P" | jq '{enabled, toxics: [.toxics[].name]}' ;;
  *) echo "usage: $0 slow [ms] | down | reset | status"; exit 1 ;;
esac
