# Maven-free domain test runner

A minimal stand-in for the few JUnit 5 APIs the domain tests use (same method signatures as the real ones), plus a
reflection runner. It exists so the pure-domain tests can be compiled and executed where Maven Central is not
reachable. It is **not** a replacement for JUnit: `mvn test` remains the real gate. The tests are ordinary JUnit 5
sources and run unchanged under both.

    scripts/dev/run-domain-tests.sh
