#!/usr/bin/env bash
# Professional QA suite: functional, negative, security, concurrency, assistant and performance tests over real HTTP.
# Writes slice/test/QA-REPORT.md. Needs only a JDK 21. Exit 0 = every test case passed.
set -euo pipefail
cd "$(dirname "$0")/../.."
scripts/slice/build.sh
mkdir -p build/slice/test-classes
java -m jdk.compiler/com.sun.tools.javac.Main -proc:none -Xlint:-options -cp build/slice/classes \
     -d build/slice/test-classes slice/src/test/java/claimflow/slice/SliceE2E.java slice/src/test/java/claimflow/slice/SliceQA.java
java -cp build/slice/classes:build/slice/test-classes claimflow.slice.SliceQA
