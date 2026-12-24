#!/usr/bin/env bash
# Starts RabbitMQ with a password nobody chose. Runs in the event-bus container, not by you.
#
# RabbitMQ's own setting for a password counts only when its data is first created, so an existing
# installation would keep its old one. Definitions are applied at every start instead.
set -euo pipefail
umask 077

secrets=/run/broker # a volume that only this container and the backend's mount
password=$secrets/spring.rabbitmq.password
if [ ! -s "$password" ]; then
  head -c 32 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' >"$password.new"
  mv "$password.new" "$password"
fi
echo cka >"$secrets/spring.rabbitmq.username"
chmod 444 "$secrets"/* # the backend runs as another user

# Earlier versions created "guest" with the password "guest". An empty hash means it cannot sign in.
cat >/etc/rabbitmq/cka.json <<JSON
{"users": [
   {"name": "cka", "password": "$(cat "$password")", "tags": "administrator"},
   {"name": "guest", "password_hash": "", "tags": ""}],
 "vhosts": [{"name": "/"}],
 "permissions": [{"user": "cka", "vhost": "/", "configure": ".*", "write": ".*", "read": ".*"}]}
JSON
echo 'load_definitions = /etc/rabbitmq/cka.json' >/etc/rabbitmq/conf.d/90-cka.conf
chown rabbitmq /etc/rabbitmq/cka.json /etc/rabbitmq/conf.d/90-cka.conf

exec docker-entrypoint.sh rabbitmq-server
