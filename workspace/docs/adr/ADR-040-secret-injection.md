# ADR-040 — Secret injection: Vault agent sidecar

Vault agent injects DB/Redis/Kafka/PSP creds as files at pod start; app reads
files, never env vars (env leaks via /proc and crash dumps). Rotation drill =
pod restart picks up new secret. Git/images carry zero credentials, enforced
by CI secret-grep + Trivy gates.
