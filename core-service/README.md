# Core Platform Service

Independent Java 21 and Spring Boot Core Maven project defined by `STRUCT-D02`.

Run the fast quality gate with `./mvnw -B -ntp verify -DskipITs` (or `mvnw.cmd` on Windows). Run the full service gate with `./mvnw -B -ntp verify`.

Production code uses the `com.scigraphrag.core` root. Business code is added below `modules/<feature>` only when a feature task needs it; no empty feature packages are kept. Cross-cutting HTTP primitives live in `common`, framework wiring in `config`, and future outbound adapters and messaging mechanics remain in their dedicated top-level boundaries from `STRUCT-D02`.

Every MapStruct mapper must reference `CoreMapperConfig`, which fixes Spring component model, constructor injection, and `ReportingPolicy.ERROR` for unmapped targets.

The `prod` profile requires externally supplied JWT issuer/audience/key material and refresh-token pepper. Local and test profiles do not contain production credentials or security defaults.
