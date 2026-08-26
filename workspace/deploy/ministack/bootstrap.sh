#!/usr/bin/env bash
# Guide 120 ministack bootstrap — one command, idempotent, pinned versions.
set -euo pipefail
K3D_CLUSTER="${K3D_CLUSTER:-openride}"

command -v k3d >/dev/null || { echo "install k3d first"; exit 1; }
command -v helm >/dev/null || { echo "install helm first"; exit 1; }

# cluster (idempotent: create only if missing)
k3d cluster get "$K3D_CLUSTER" >/dev/null 2>&1 || \
  k3d cluster create "$K3D_CLUSTER" --agents 2 --wait

kubectl config use-context "k3d-$K3D_CLUSTER"
kubectl create namespace observability --dry-run=client -o yaml | kubectl apply -f -
kubectl create namespace platform --dry-run=client -o yaml | kubectl apply -f -
kubectl create namespace openride --dry-run=client -o yaml | kubectl apply -f -

helm repo add prometheus-community https://prometheus-community.github.io/helm-charts >/dev/null 2>&1 || true
helm repo add grafana https://grafana.github.io/helm-charts >/dev/null 2>&1 || true
helm repo add jaegertracing https://jaegertracing.github.io/helm-charts >/dev/null 2>&1 || true
helm repo add bitnami https://charts.bitnami.com/bitnami >/dev/null 2>&1 || true
helm repo add argo https://argoproj.github.io/argo-helm >/dev/null 2>&1 || true
helm repo update >/dev/null

# pinned installs (upgrade = no-op when identical)
helm upgrade --install kube-prometheus prometheus-community/kube-prometheus-stack \
  --namespace observability --version 62.7.0 -f "$(dirname "$0")/../helm/values-observability.yaml"
helm upgrade --install loki grafana/loki-stack \
  --namespace observability --version 2.10.1
helm upgrade --install tempo grafana/tempo \
  --namespace observability --version 1.10.1
helm upgrade --install jaeger jaegertracing/jaeger \
  --namespace observability --version 0.72.0
helm upgrade --install keycloak bitnami/keycloak \
  --namespace platform --version 22.2.0 \
  --set auth.adminUser=admin --set auth.adminPassword=admin-dev-only
helm upgrade --install vault bitnami/vault \
  --namespace platform --version 1.5.9 --set server.dev.enabled=true
helm upgrade --install argocd argo/argo-cd \
  --namespace platform --version 7.3.11

# wait for health
for dep in $(kubectl get deployments -n observability -o name); do
  kubectl rollout status "$dep" -n observability --timeout=180s
done
echo "ministack ready"
