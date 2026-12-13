#!/usr/bin/env bash
# Starts the ClaimFlow slice on http://127.0.0.1:8080 (or the port you pass). Needs only a JDK 21.
set -euo pipefail
cd "$(dirname "$0")/../.."
scripts/slice/build.sh
exec java -cp build/slice/classes claimflow.slice.Main "${1:-8080}" slice/web
