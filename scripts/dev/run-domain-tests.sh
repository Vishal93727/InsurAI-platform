#!/usr/bin/env bash
# Compiles and runs every dependency-free domain test (fraud rules, AI extraction, claim workflow, documents,
# identity, reviewer assignment) with the JUnit stand-in in tools/junit-shim. Needs only a JDK 21.
# Tests that need Spring, AssertJ or Testcontainers (everything else) run under `mvn test` / `mvn verify`.
set -euo pipefail
cd "$(dirname "$0")/../.."
M=backend/src/main/java/com/insurai/platform/core
T=backend/src/test/java/com/insurai/platform/core
OUT=$(mktemp -d)
find tools/junit-shim \
     $M/claimfraud/domain $M/ai $M/document/domain $M/identity/domain $M/claim/domain $M/shared/domain \
     $M/fraud/domain $M/product/domain \
     $T/claimfraud/domain $T/ai $T/document/domain $T/identity/domain \
     $T/claim/domain/ClaimWorkflowTest.java $T/claim/domain/ReviewerAssignerTest.java \
     -name '*.java' > "$OUT/sources.txt"
java -m jdk.compiler/com.sun.tools.javac.Main -proc:none -Xlint:-options -d "$OUT/classes" @"$OUT/sources.txt"
CLASSES=$(grep -rlE '@Test' $T/claimfraud $T/ai $T/document $T/identity $T/claim/domain/ClaimWorkflowTest.java $T/claim/domain/ReviewerAssignerTest.java \
  | sed -e "s|backend/src/test/java/||" -e 's|\.java$||' -e 's|/|.|g' | grep -v 'ExtractionAgentTest.FakeLlm')
java -cp "$OUT/classes:backend/src/test/resources" TestRunner $CLASSES
