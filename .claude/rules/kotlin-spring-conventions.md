---
description: Kotlin and Spring conventions — imports, injected-dependency names, DTO annotation targets, ExpectedException, log language and @Transactional placement.
paths:
  - "**/*.{kt,java,kts}"
---

# Kotlin · Spring Conventions

- Import types. Do not write fully qualified names inline.
- Name a constructor-injected dependency, and its field or property, after its declared type in lower
  camel case. For example, inject `S3Client` as `s3Client`.
- Kotlin DTO properties use `@field:` for Jackson annotations and Bean Validation constraints. Put a
  request-body property's schema metadata in one `@get:Schema`, so that springdoc reads it from the
  getter. Use `@param:Schema` on query DTO properties and `@field:Schema` on response properties.
- Business failures use `ExpectedException` directly, without subclasses or wrappers, when the project
  has it. User-facing messages use Korean 합쇼체, end with a period, and do not include dynamic IDs or
  names.
- Log messages are English sentences that start with a verb.
- Business transactions go on service methods, never on classes: `@Transactional` for writes and
  `@Transactional(readOnly = true)` for database reads. Methods that only call a provider or a cache do
  not need a database transaction.

Adapted from team-cowork/cowork-server (MIT).
