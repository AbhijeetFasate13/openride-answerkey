# ADR-041 — Service mesh deferred

Linkerd/Istio would give mTLS + retries + telemetry, but at monolith scale the
cost (sidecar overhead, upgrade coupling, operational surface) outweighs
benefits. Revisit at service split (post-140). Interim: NetworkPolicy
default-deny + JWT service tokens cover the contracted boundaries.
