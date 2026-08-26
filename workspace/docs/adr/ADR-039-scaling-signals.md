# ADR-039 — Scaling signals

location-gateway: ws_connections_active 5k/pod · consumers: consumer lag
≤10k msgs (CPU idles while lag grows — the exact failure CPU-HPA misses) ·
stateless API: RPS adapter at guide-110 per-pod capacity · matching: queue
depth. KEDA preferred over prometheus-adapter for the lag signal (native
scaler, no adapter math to maintain).
