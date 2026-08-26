# Guide 130 chaos experiments

Environment note (A-1301): Chaos Mesh requires Kubernetes; this environment
runs compose/native. Experiments E1/E3/E5/E6 ship as Chaos Mesh manifests
(k8s-ready) but are NOT EXECUTED here — recorded honestly per file.
E2/E7/E8 are executed live via in-process/container-level injection
(scripts/evidence-g130.sh) because those failure modes are reachable without
a cluster.
