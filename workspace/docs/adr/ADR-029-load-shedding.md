# ADR-029 — Priority load shedding at the edge

Reproduced failure: unbounded acceptance means overload degrades EVERYONE —
no request class survives (pre-shedding behavior during ladder floods).

Pattern: servlet filter tracks in-flight requests; P2 sheds above soft-cap(48),
P1 above hard-cap(64), P0 only above absolute-cap(80). Shed response:
503 + Retry-After: 2 + X-Shedded header. EXEMPT routes are shed-PROOF at every
level — control plane must survive the overload it exists to fix
(F-085-11: the first implementation 503'd its own unpark endpoint).

New failure accepted: misclassified P0 paths would be protected wrongly; the
priority table is code-reviewed contract surface. Shed work assumes idempotent
clients (true for all money endpoints by construction).
