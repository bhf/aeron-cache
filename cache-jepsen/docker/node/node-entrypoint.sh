#!/usr/bin/env bash
# Install the control node's public key for root, then run sshd in the
# foreground as PID 1. The private half lives only on the control node.
set -euo pipefail

mkdir -p /root/.ssh
chmod 700 /root/.ssh

if [ -f /opt/ssh/id.pub ]; then
  cp /opt/ssh/id.pub /root/.ssh/authorized_keys
  chmod 600 /root/.ssh/authorized_keys
else
  echo "WARNING: /opt/ssh/id.pub not mounted; root ssh login will fail" >&2
fi

exec /usr/sbin/sshd -D -e
