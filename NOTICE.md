

## What was changed

The three code bases were combined into one application: packages renamed, configuration, security, messaging and
build unified, and a number of issues fixed. The full list is in [docs/MERGE-NOTES.md](docs/MERGE-NOTES.md). The
original authors are not responsible for the merge or its defects, and the merged work has not been endorsed by
them.

## Third-party software

Built on Spring Boot, Spring Security, Spring Data, Spring Kafka, Spring Batch, Hibernate, Flyway, PostgreSQL,
Redis, Apache Kafka, Micrometer, OpenTelemetry, springdoc-openapi, JJWT, the AWS SDK for Java, OpenPDF, React,
Vite, Bootstrap and others, each under its own licence. The Docker images pull further components (RustFS,
Mailpit, Prometheus, Grafana, Tempo) that are not part of this repository.

All data in the demo scripts and seeders is synthetic. E-mail addresses end in `example.test` or `.local`.
