#!/usr/bin/env bash
# Builds the slice and runs the end-to-end test over real HTTP. Needs only a JDK 21. Exit 0 = every check passed.
set -euo pipefail
cd "$(dirname "$0")/../.."
scripts/slice/build.sh
mkdir -p build/slice/test-classes
java -m jdk.compiler/com.sun.tools.javac.Main -proc:none -Xlint:-options -cp build/slice/classes \
     -d build/slice/test-classes slice/src/test/java/claimflow/slice/SliceE2E.java
java -cp build/slice/classes:build/slice/test-classes claimflow.slice.SliceE2E
