#!/usr/bin/env bash
# T07 — the backend talks to the real broker in this environment.
#
# Deliberately NOT a repeat of RabbitEventBusTest. That test already proves publish and
# subscribe against a real RabbitMQ, including serialisation and routing, but it does so
# against a Testcontainers broker whose address Spring Boot injects for it. What it cannot
# prove is the wiring *here*: that EVENT_BUS_HOST resolves on the Compose network, that the
# password the broker made is the one the backend uses, and that the exchange the code expects
# is the exchange that actually exists. Those are the ways this breaks in the real stack while
# every unit test stays green.
#
# New to bash? lib.sh's header comment explains the recurring idioms used here.
set -euo pipefail
cd "$(dirname "$0")/../.."   # app/
source scripts/tests/lib.sh
FAILURES=0

healthy event-bus \
  && pass "event-bus is healthy" \
  || fail "event-bus never became healthy"

# The exchange is declared by the backend at startup, not by this script and not by the
# image — so its existence is evidence the application connected and completed its
# declarations, which a mere TCP check on 5672 would not give.
exchange_declared() { broker_api "/exchanges/%2F/cka.events" >/dev/null 2>&1; }
wait_for 60 exchange_declared \
  && pass "the backend declared the cka.events exchange" \
  || fail "cka.events was never declared — did the backend fail to connect to the broker?"

# Topic, specifically. A direct exchange would still pass the check above while quietly
# breaking AuditTrail, which binds a wildcard to receive all six event types (T05).
if exchange_declared; then
  TYPE=$(broker_api "/exchanges/%2F/cka.events" | sed -n 's/.*"type":"\([a-z]*\)".*/\1/p')
  [ "$TYPE" = "topic" ] \
    && pass "cka.events is a topic exchange, so wildcard bindings work" \
    || fail "cka.events is '$TYPE', not topic — wildcard subscriptions will not match"
fi

# One connection from the application itself. Proves the password and host are
# usable, rather than only that the broker is listening.
backend_connected() { [ "$(broker_api "/connections" | grep -c '"state":"running"' || true)" -gt 0 ]; }
wait_for 60 backend_connected \
  && pass "the backend holds an open connection to the broker" \
  || fail "no running connection on the broker — check EVENT_BUS_HOST and the broker-password volume"

# The broker files its data under its hostname, and Docker invents a new one for every container
# unless Compose fixes it. Only the composed stack has that setting, so only this can check it.
broker_api /overview | grep -q '"node":"rabbit@event-bus"' \
  && pass "the broker's hostname is fixed, so a recreated container finds its queues" \
  || fail "the broker's hostname is not event-bus — recreating it would lose every waiting event"

exit $(( FAILURES > 0 ))
