# PROTOCOL NOTES — Guide 120 Kubernetes & GitOps

Original pinned: sha256 of ORIGINAL_GUIDE_120.md (see .sha256 file)

## Environment declaration (up-front, honest)

k3d/helm/argocd/trivy binaries are NOT installed in this validation
environment; kubectl is. Running a live cluster is therefore out of reach for
this pass. Validation strategy:

- **A-1201 artifacts-as-code:** the complete ministack bootstrap, Helm chart,
  ArgoCD ApplicationSet, Keycloak realm export, NetworkPolicies and Trivy CI
  gate are authored as real files and validated by (a) YAML parse checks,
  (b) helm-template-equivalent structural assertions where helm is absent,
  (c) idempotency-by-construction review (set -e, exist-checks).
- **A-1202 RBAC matrix:** enforced IN PRODUCT via Spring Security resource
  server + role claims; the contracted matrix is tested cell-by-cell with
  injected JWTs (spring-security-test jwt() mutator — no live Keycloak needed),
  including expired/tampered tokens. This is the strongest gate and it runs.
- **A-1203 probe/resource values** cite guide-110 measurements in values.yaml
  comments (nearby p99 ≈5 ms ⇒ readiness threshold; payment pool sizing etc).
- **A-1204 scaling signals** encoded as HPA/KEDA manifests per contract table;
  live scale drills deferred with the cluster (recorded, not hidden).
- **A-1205 secret injection:** Vault agent sidecar template pattern shipped;
  secret-scan gate = grep-based CI step over repo + rendered templates.
