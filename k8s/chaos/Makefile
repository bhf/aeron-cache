# Litmus chaos tests. See README.md. Every target acts on CONTEXT explicitly, never on whichever kube
# context is current. It defaults to the root Makefile's Minikube profile; CI passes its kind context.
CONTEXT ?= aeroncache
NAMESPACE ?= aeroncache
SCENARIO ?= leader-pod-delete

# Any further run parameter, e.g. CHAOS_ARGS="-Pchaos.writers=8 -Pchaos.failOnViolation=true"
CHAOS_ARGS ?=

LITMUS_REPO := https://litmuschaos.github.io/litmus-helm/
LITMUS_CORE_VERSION := 3.31.1
LITMUS_EXPERIMENTS_VERSION := 3.31.0

HELM := helm --kube-context $(CONTEXT)
KUBECTL := kubectl --context $(CONTEXT)

.PHONY: deploy install test uninstall

# The backend the scenarios need: the RAFT cluster and its HTTP interface. Skip if already deployed.
deploy:
	HELM_KUBECONTEXT=$(CONTEXT) $(MAKE) -C ../helm install-cluster install-http
	$(KUBECTL) -n $(NAMESPACE) rollout status statefulset/aeroncache-cluster --timeout=300s
	$(KUBECTL) -n $(NAMESPACE) rollout status statefulset/aeroncache-http --timeout=300s

# The Litmus operator and CRDs (no ChaosCenter), plus its stock experiments, which have to live in the
# namespace they are run in.
install:
	$(HELM) upgrade --install litmus-core litmus-core --repo $(LITMUS_REPO) --version $(LITMUS_CORE_VERSION) \
		-n litmus --create-namespace --wait --timeout 5m
	$(HELM) upgrade --install kubernetes-chaos kubernetes-chaos --repo $(LITMUS_REPO) \
		--version $(LITMUS_EXPERIMENTS_VERSION) -n $(NAMESPACE)

test:
	cd ../.. && ./gradlew --console=plain :cache-integration:chaos:test \
		-PskipIntegrationTests=false -PjibDockerOnBuild=false \
		-Pchaos.kubeContext=$(CONTEXT) -Pchaos.namespace=$(NAMESPACE) -Pchaos.scenario=$(SCENARIO) $(CHAOS_ARGS)

# Removes Litmus only; the cache deployment is left alone.
uninstall:
	$(KUBECTL) -n $(NAMESPACE) delete chaosengine --all --ignore-not-found
	$(HELM) uninstall -n $(NAMESPACE) kubernetes-chaos --ignore-not-found
	$(HELM) uninstall -n litmus litmus-core --ignore-not-found
