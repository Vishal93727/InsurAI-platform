#!/usr/bin/env bash
# Compiles the ClaimFlow slice with the platform's real domain code. Needs only a JDK 21 (no Maven, no network).
set -euo pipefail
cd "$(dirname "$0")/../.."
M=backend/src/main/java/com/insurai/platform/core
OUT=${SLICE_OUT:-build/slice}
rm -rf "$OUT" && mkdir -p "$OUT/classes"
find $M/claimfraud/domain $M/ai $M/document/domain $M/identity/domain $M/claim/domain $M/shared/domain \
     $M/fraud/domain $M/product/domain slice/src/main -name '*.java' > "$OUT/sources.txt"
java -m jdk.compiler/com.sun.tools.javac.Main -proc:none -Xlint:-options -d "$OUT/classes" @"$OUT/sources.txt"
echo "compiled $(wc -l < "$OUT/sources.txt") files -> $OUT/classes"
