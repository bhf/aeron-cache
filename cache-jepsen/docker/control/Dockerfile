# Jepsen control node: runs the test (lein), SSHes out to the DB nodes, and
# renders Knossos/Elle + perf plots (gnuplot). The project source is bind-mounted
# at runtime; project.clj is copied first so `lein deps` caches the heavy jepsen
# dependency tree into an image layer.
FROM clojure:temurin-21-lein-2.11.2

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        gnuplot \
        openssh-client \
        iputils-ping \
    && rm -rf /var/lib/apt/lists/* \
    && mkdir -p /root/.ssh \
    && printf 'Host *\n  StrictHostKeyChecking no\n  UserKnownHostsFile /dev/null\n  LogLevel ERROR\n' > /root/.ssh/config \
    && chmod 700 /root/.ssh \
    && chmod 600 /root/.ssh/config

WORKDIR /jepsen
COPY project.clj /jepsen/project.clj
RUN lein deps

# Source (incl. src/) is bind-mounted over /jepsen at runtime; run.sh execs the
# test into this container.
CMD ["sleep", "infinity"]
