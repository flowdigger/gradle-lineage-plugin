# Changelog

Notable changes to this project are documented here. Historical versions are
reconstructed from repository history and release metadata.

## [Unreleased]

### Added
- Add profile-driven source processing for Java, PL/SQL, T-SQL, configuration,
  and custom strategies, with per-stage asset, parameter, task, and output
  overrides.
- Add Java value-flow lineage, T-SQL observation, schema-isolated SQL indexes
  and flows, ArchiMate Exchange conversion, and per-application GraphML, RDF,
  and JSON exports.
- Bundle default pipeline assets in the plugin and expose them by logical path.
- Add optional `lineagePipeline.systemId` and typed stitching references
  (`kind`, `source-ref`, `target-ref`) on SQL and Java direct flows; stitch on
  equal refs across languages, with view promotion in merge and Schematron checks.
- Add Java flow catalogs: built-in catalog, profile `catalogs`, validated merge task
  `mergeJavaFlowCatalog<SourceSet>`, and source-set `component`/`packageComponents`
  emitted as `component` on Java direct flows.
- Observe Java semantic facts: types (records, interfaces, enums, supertypes, annotations,
  constant fields), method return types and annotations, chained receivers, constant
  argument values, and synthetic record/Lombok accessors.
- Derive catalog-driven Java flows: entries, passthroughs, SQL carriers with a lightweight
  DML analyzer (column-level binds, routine calls), sinks, method invocations, record field
  access and diagnostics; add `routine-ref` on SQL direct flows.
- Resolve Java interface calls via class-hierarchy analysis (`@Primary` narrowing) and
  compute per-entry reachability closure `5.merge/lineage-reachability.xml`
  (`computeLineageReachability`, bounded by `reachabilityMaxRounds`).
- Accept short parser plugin names (`java`, `plsql`, `tsql`) as shorthand for
  their full plugin IDs.

### Changed
- Use `buildRoot` as canonical lineage output configuration; remove the legacy
  `lineageBuildRoot` DSL property and `-PlineageBuildRoot` override.
- Default Java, PL/SQL, and T-SQL parser `force` to `false`; set the
  `parseLineageSources` stage parameter to `true` to reparse selected files.

### Security
- Disable DTD and external entity processing in stitched-lineage and VRE
  coverage XML checks.

## [1.0.1] - 2026-11-10

### Fixed
- Correct Gradle plugin marker metadata and canonical plugin IDs for published
  plugin resolution.

### Build and CI
- Prepare Maven Central publication and signing; migrate project checks to
  shared workflows.
- Make TestKit fixtures independent of externally published companion plugins.

## [1.0.0]

### Added
- Provide Gradle plugin for SQL and Java lineage across parsing, observation,
  direct-flow derivation and validation, merging, stitching, export, and
  publication.
- Sync configured source repositories and generate application lineage from
  source, SQL, configuration, and architecture inputs.
- Export lineage as GraphML, RDF, and JSON, including graph-layout enrichment.
- Add lifecycle tasks and clean behavior for managing pipeline outputs.

### Build and CI
- Add automated Gradle tests and CI checks, including code scanning.
