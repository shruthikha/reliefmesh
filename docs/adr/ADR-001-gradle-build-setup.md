# ADR-001: Gradle build setup

Status: Accepted (2026-12-20)

## Context

ReliefMesh has several Kotlin modules (`engine`, `simulator`, `android`, `cloud`)
that share libraries such as Kotlin and JUnit. Library versions must stay the same
across modules, and the build must be easy for a beginner to read.

## Options

1. **Version catalog** (`gradle/libs.versions.toml`): all versions in one file,
   and modules refer to them by name.
2. **Versions in each module's build file**: simplest, but the same version is
   copied into every module and can drift apart.
3. **Version catalog plus a convention plugin** (`build-logic/`): shared settings
   written once, but the most concepts up front and slower first builds.

## Decision

Option 1: a Gradle multi-module build using the Kotlin DSL and a version catalog,
pinned through the Gradle wrapper (Gradle 9.9.4, Kotlin 2.5.0, JUnit 6.1.3, JDK 21).

## Consequences

- A version bump is a one-line change in `libs.versions.toml`.
- This matches the default layout of new Android Studio projects (Phase 3).
- Per-module settings such as `jvmToolchain(21)` are still repeated in each module.
  If that repetition grows, move it to a convention plugin (option 3).
