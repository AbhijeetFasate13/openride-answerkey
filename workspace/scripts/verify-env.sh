#!/usr/bin/env bash
# Stage 0 gate: verify the toolchain required by every guide.
set -euo pipefail

fail() { echo "✗ $1" >&2; exit 1; }
ok()   { echo "✓ $1"; }

command -v java >/dev/null 2>&1 || fail "java not found — install JDK 21+ (Temurin recommended)"
JAVA_VER=$(java -version 2>&1 | head -1)
JAVA_MAJOR=$(echo "$JAVA_VER" | sed -E 's/.*version "([0-9]+)".*/\1/')
[ "$JAVA_MAJOR" -ge 21 ] || fail "JDK 21+ required (virtual threads), found: $JAVA_VER"
ok "JDK $JAVA_MAJOR ($JAVA_VER)"

command -v mvn >/dev/null 2>&1 || fail "mvn not found — install Maven 3.9+"
MVN_MAJOR=$(mvn -v 2>/dev/null | head -1 | sed -E 's/.* ([0-9]+)\..*/\1/')
[ "$MVN_MAJOR" -ge 3 ] || fail "Maven 3.9+ required"
ok "Maven ($(mvn -v | head -1))"

command -v docker >/dev/null 2>&1 || fail "docker not found — install Docker Desktop or colima"
docker info >/dev/null 2>&1 || fail "docker daemon not running"
ok "Docker daemon reachable"

docker compose version >/dev/null 2>&1 || fail "docker compose v2 plugin not found"
ok "docker compose ($(docker compose version --short))"

command -v git >/dev/null 2>&1 || fail "git not found"
ok "git ($(git --version | sed 's/git version //'))"

command -v make >/dev/null 2>&1 || fail "make not found"
ok "make ($(make --version | head -1 | sed -E 's/.* ([0-9.]+)$/\1/'))"

if command -v k6 >/dev/null 2>&1; then
  ok "k6 ($(k6 version 2>/dev/null | head -1)) — needed from guide 110"
else
  echo "○ k6 not installed (optional until guide 110 — https://k6.io)"
fi

echo ""
echo "Toolchain ready. Next: make up, then open docs/guides/000-setup-environment.md"
