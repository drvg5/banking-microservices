#!/usr/bin/env bash
# Stage 2: poke at Kafka and the outbox. Runs the Kafka CLI tools inside the kafka container.
set -euo pipefail
K="docker compose exec -T kafka /opt/kafka/bin"
B="--bootstrap-server localhost:9092"
PSQL="docker compose exec -T postgres psql -U bank -d transaction_db -c"

case "${1:-help}" in
  topics)  $K/kafka-topics.sh $B --list ;;
  # Print every message on a topic (default: transaction outcomes) with its key and partition.
  tail)    $K/kafka-console-consumer.sh $B --topic "${2:-banking.transactions.events}" --from-beginning \
             --property print.key=true --property print.partition=true --timeout-ms "${3:-5000}" 2>/dev/null || true ;;
  # Consumer groups, their committed offsets and lag.
  lag)     $K/kafka-consumer-groups.sh $B --describe --all-groups 2>/dev/null ;;
  # Rewind notification-service to the start of the topic. Every event is delivered AGAIN;
  # the idempotent consumer must not create a single extra notification.
  replay)  docker compose stop notification-service
           $K/kafka-consumer-groups.sh $B --group notification-service --topic banking.transactions.events \
             --reset-offsets --to-earliest --execute
           docker compose start notification-service ;;
  # Messages that failed for good. The reason is in the kafka_dlt-exception-* headers
  # (add --property print.headers=true, or open kafka-ui).
  dlt)     $K/kafka-console-consumer.sh $B --include '.*\.DLT' --from-beginning --timeout-ms 5000 \
             --property print.key=true --property print.partition=true 2>/dev/null || true ;;
  # Outbox rows not yet on Kafka (should be ~0 unless Kafka is down).
  outbox)  $PSQL "select count(*) filter (where published_at is null) as unpublished,
                         count(*) as total, max(attempts) as max_attempts from outbox_events;" ;;
  *) echo "usage: $0 topics | tail [topic] [timeout-ms] | lag | replay | dlt | outbox"; exit 1 ;;
esac
