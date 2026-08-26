# Guide 120 — Platform: Kubernetes & GitOps

> **Status:** ready
> **Est. effort:** 25–30 hours
> **Prerequisites:** guides 100, 110

---

## 1. Goal & the forcing problem

**Goal:** the whole system runs on local Kubernetes ("ministack": k3d + observability
+ Keycloak + Vault + ArgoCD), deployed by git merge alone, scaling on signals that
matter, with secrets that never touch an image, and OIDC-backed authn/authz.

**The forcing problem:** four failures of hand-operated infrastructure:

1. **Snowflake servers** — what's running is whatever someone ran on Friday afternoon.
   No diff, no review, no rollback. GitOps makes the repo the only source of truth:
   drift is a bug, rollback is `git revert`.
2. **Blind autoscaling** — CPU-based HPA scales *after* CPU rises, which for Kafka
   consumers and WS gateways is precisely wrong: lag grows and connections pile up
   while CPU idles. Scale on the signal users feel.
3. **Secrets in places secrets go to die** — baked into images, committed as
   plaintext YAML, shared in chat. A leaked credential is a permanent liability.
4. **Unauthenticated APIs** — everything so far trusted headers. Real systems prove
   identity (OIDC) and enforce authorization (RBAC) at every boundary.

**Before you build, answer in writing:**
- What does reconciliation-based deployment change about rollbacks?
- Why is your Kafka lag metric a better scaling signal than CPU — for whom exactly?
- Where does your JWT validation happen, and why there?

## 2. Research topics

Start from [`references/14-kubernetes-platform.md`](../references/14-kubernetes-platform.md)
and [`references/16-security.md`](../references/16-security.md):

- K8s primitives — *Deployment/Service/Ingress/ConfigMap/Secret/PDB/NetworkPolicy*
- Probes revisited — *startup vs readiness vs liveness; timeout math from real data*
- Resource requests/limits & QoS classes — *what gets evicted first under pressure*
- HPA on custom metrics — *the metrics-adapter path; why lag > CPU for consumers*
- Helm values/templating — *one chart, many environments*
- ArgoCD app-of-apps — *reconciliation, sync waves, drift detection*
- Terraform — *state management; provisioning the ministack scaffolding*
- Vault injection — *agent/CSI sidecar vs init-container patterns*
- OIDC flows — *authorization-code + PKCE for humans; client-credentials for services*
- Keycloak realm design — *roles rider/driver/admin; token claims → Spring Security*
- Trivy — *image scanning gates in CI*

## 3. Contracts (fixed)

### Ministack (`deploy/ministack/bootstrap.sh` — one command)

k3d cluster · Prometheus/Grafana/Loki/Tempo · Keycloak · Vault · ArgoCD.
All installed via Helm with pinned versions. Script idempotent; teardown clean.

### Deployment model

- One Helm chart per service (+ umbrella chart), values per environment
- ArgoCD ApplicationSet watching this repo; merge to `main` = deploy to dev;
  tags = release candidate
- Every service defines: probes (values justified by guide 030/080 data),
  resources (requests from guide 110 measurements), PDB (≥1 during voluntary
  disruptions), NetworkPolicy default-deny with explicit allows
- Secrets: Vault agent injection; images and git contain zero credentials
  (enforced by scan gate)

### Autoscaling

| Service | Signal | Target |
|---|---|---|
| location-gateway | ws_connections_active | 5k/pod |
| dispatch/matching | queue depth or match SLA burn | contract |
| kafka consumers | consumer lag | ≤ 10k msgs lag |
| stateless APIs | RPS via adapter | guide 110 capacity/pod |

### Security

- Keycloak realm: clients `web`, `driver-app`, `internal-services`; roles
  rider/driver/admin mapped into token claims
- All `/api/v1/*` require valid JWT (resource-server); RBAC matrix enforced:

| Endpoint class | rider | driver | admin |
|---|---|---|---|
| own trips/payments read-write | ✓ | ✓(own) | ✓ |
| any trip cancel/refund | ✗ | ✗ | ✓ |
| driver online/offline | ✗ | ✓(self) | ✓ |
| admin search/suspend | ✗ | ✗ | ✓ |

- Service-to-service: internal endpoints require service tokens (client-credentials);
  mTLS deferred to ADR discussion (Linkerd note)
- CI adds Trivy gate: HIGH/CRITICAL vulns block merge (config allowlist for unfixables)

## 4. Build tasks

1. Bootstrap script: k3d + pinned helm installs; verify script asserts all healthy.
2. Helm charts for each service; migrate compose config into values.
   *Check:* `helm template` renders; deploy to k3d passes smoke tests.
3. Probes + resources from YOUR guide 110 numbers (not defaults) — cite them.
4. ArgoCD: repo connected, ApplicationSet syncing dev. *Check:* git commit changes
   deployed image tag → cluster follows without kubectl.
5. Drift drill: manual kubectl edit → ArgoCD reverts it. Timeline recorded.
6. HPA + metrics pipeline (prometheus-adapter or KEDA): scale-out drill per contracted
   signal — generate load, watch pods rise, load drop, scale-in (with stabilization).
7. Vault: inject DB/Redis/Kafka/PSP creds; strip env-var secrets from manifests.
   *Check:* secret-scan gate proves images/git clean; pod restart picks up rotated
   secret.
8. Keycloak realm-as-code (realm export committed); integrate Spring Security
   resource server; implement RBAC matrix.
   *Check:* automated authz-matrix test hits every cell of the table above.
9. NetworkPolicies: default-deny; only contracted paths open.
   *Check:* blocked-path probe fails, allowed-path works.
10. Trivy gate in CI + base-image slimming until clean (or documented allowlist).

**Out of scope:** multi-cluster (140 discusses), production cloud, cert-manager
TLS automation (note in ADR), Istio/Linkerd install (ADR compares; defer).

## 5. Acceptance gates

- [ ] One-command ministack bootstrap from clean machine; idempotent re-run
- [ ] Full system deployable via git merge alone; rollback = revert (drill timed)
- [ ] Pod-kill self-heal within PDB constraints under load (no SLO breach)
- [ ] Scaling drills per signal table: pods rise/fall with the RIGHT metric
- [ ] Secret hygiene: scans prove no creds in git/images; rotation drill works
- [ ] Authz matrix test green across all cells; expired/tampered JWT rejected
- [ ] NetworkPolicy: forbidden paths demonstrably blocked
- [ ] CI Trivy gate blocking on HIGH/CRITICAL
- [ ] ADRs: *probe/resource values (citing guide 110)*, *scaling signals*,
      *secret injection pattern*, *service mesh defer decision*

## 6. AI guardrails

**Permitted:** "My HPA doesn't see the custom metric — here are the adapter logs." ·
"Review my NetworkPolicy for unintended allows."
**Banned:** "Generate my Helm chart" · "Write the Keycloak realm."

## 7. Exit checklist

- [ ] All gates checked
- [ ] ADRs filed
- [ ] Journal: what broke during the first ArgoCD sync, and what that taught you
      about your manifests
- [ ] Compared with `main`
