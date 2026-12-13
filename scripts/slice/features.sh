#!/usr/bin/env bash
# Tests for the document-level checks, member onboarding and the HR view. Needs only a JDK 21.
set -euo pipefail
cd "$(dirname "$0")/../.."
scripts/slice/build.sh
mkdir -p build/slice/test-classes
java -m jdk.compiler/com.sun.tools.javac.Main -proc:none -Xlint:-options -cp build/slice/classes \
     -d build/slice/test-classes slice/src/test/java/claimflow/slice/SliceE2E.java slice/src/test/java/claimflow/slice/SliceDocs.java slice/src/test/java/claimflow/slice/Onboarding.java slice/src/test/java/claimflow/slice/Features2.java
java -cp build/slice/classes:build/slice/test-classes claimflow.slice.SliceDocs
