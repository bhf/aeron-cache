(defproject aeroncache-jepsen "0.1.0-SNAPSHOT"
  :description "Jepsen consistency tests for Aeron Cache (RAFT clustered KV store)"
  :url "https://github.com/bhf/aeron-cache"
  :main aeroncache.jepsen.core
  :dependencies [[org.clojure/clojure "1.11.3"]
                 [jepsen "0.3.5"]
                 [clj-http "3.13.0"]
                 [cheshire "5.13.0"]
                 [slingshot "0.12.2"]]
  ;; Knossos linearizability analysis is memory-hungry; give it room.
  :jvm-opts ["-Djava.awt.headless=true" "-Xmx6g"]
  :repl-options {:init-ns aeroncache.jepsen.core})
