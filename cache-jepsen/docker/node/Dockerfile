# Jepsen DB node: runtime only (JRE + sshd + iptables). The cluster fat jar is
# NOT baked in -- it is bind-mounted at /opt/aeron-cache from the host's freshly
# built build/libs, and Jepsen's db.clj starts/stops/kills it over SSH. sshd is
# PID 1 so the cluster member can be a restartable child the nemesis can kill.
FROM eclipse-temurin:25-jre

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        openssh-server \
        sudo \
        iptables \
        iproute2 \
        procps \
        iputils-ping \
    && rm -rf /var/lib/apt/lists/* \
    && mkdir -p /run/sshd \
    && ssh-keygen -A \
    && sed -i 's/^#\?PermitRootLogin.*/PermitRootLogin prohibit-password/' /etc/ssh/sshd_config \
    && sed -i 's/^#\?PubkeyAuthentication.*/PubkeyAuthentication yes/' /etc/ssh/sshd_config

COPY node-entrypoint.sh /usr/local/bin/node-entrypoint.sh
RUN chmod +x /usr/local/bin/node-entrypoint.sh

EXPOSE 22
ENTRYPOINT ["/usr/local/bin/node-entrypoint.sh"]
