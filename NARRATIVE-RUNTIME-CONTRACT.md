# Narrative ↔ Runtime Contract

Use this file as single source when syncing article narrative with technical implementation.

## 1) Pipeline phases and canonical outputs

| Phase | Runtime task | Canonical output(s) |
|---|---|---|
| `1.parse` | `parseLineageSources` | `1.parse/sql/*/ast`, `1.parse/java/*/ast` |
| `2.observe` | `extractLineageObservations` | `2.observe/{sql,java,configuration,ooxml}` |
| `3.direct-flow` | `deriveDirectFlows` | `3.direct-flow/{sql,java}` |
| `4.validate-direct-flow` | `validateDirectFlows` | `4.validate-direct-flow/direct-flows.xml` + reports |
| `5.merge` | `mergeDirectFlows` | `5.merge/direct-flows.merged.xml`, `5.merge/sql-index/*` |
| `6.stitch` | `stitchLineage` | `6.stitch/stitched-lineage.xml` + app artifacts |
| `7.validate-lineage` | `validateLineage` | `7.validate-lineage/*` |
| `8.export` | `exportLineageArtifacts` (`exportGraphML`, `exportRDF`) | `8.export/{graphml,rdf,json,graph}` |
| `9.publish` | `publishLineage` | `9.publish/artifacts` |

## 2) Configuration precedence (implementation truth)

### `lineageRepoRef` / repo `ref`

When `repo.ref` not set:
1. `-PlineageRepoRef` (legacy `-PlineageSampleRef`)
2. `LINEAGE_REPO_REF` (legacy `LINEAGE_SAMPLE_REF`)
3. current git branch (`git rev-parse --abbrev-ref HEAD`)
4. `main`

### `skipLineageValidations`

1. `-PskipLineageValidations`
2. `SKIP_LINEAGE_VALIDATIONS`
3. `lineagePipeline.skipLineageValidations`

### SQL schema domains

`sourceSet.schemas` overrides `lineagePipeline.schemaNames` as an allowlist.
Schema-qualified definitions and schema folders identify each definition's domain.
Unqualified definitions use their schema folder or the only unambiguous configured
schema; ambiguous definitions fail. Indexes are derived from observations after sync,
so first-run repository clones are included.

Definitions from multiple source sets merge within their schema. Calls, table
references, and direct flows across SQL schemas are omitted and diagnosed.
Uniform stitching connects domains only through explicit architecture or
configuration declarations; unresolved endpoints remain visible.

### `buildRoot`

1. `-PbuildRoot`
2. `LINEAGE_BUILD_ROOT`
3. `lineagePipeline.buildRoot`
4. fallback `${buildDir}/lineage-uniform`

### Default asset root (`lineagePipeline.defaults`)

Logical path `<phase>/<kind>/<file>` (e.g. `6.stitch/xsl/call-app.xsl`) resolves against:
1. `-PlineagePluginPipelineRoot` / `LINEAGE_PLUGIN_PIPELINE_ROOT`
2. included build of plugin
3. legacy `<rootProject>/build-logic/pipeline` when present
4. packaged jar assets extracted to `<rootProject>/.gradle/lineage-assets/<content-hash>/`

## 3) Profiles, runtime constraints, and scope limits

- Plugin must apply to **root project only**.
- Stages 1-5 use source-set profiles (`java`, `plsql`, `tsql`, `config`, or custom).
  Resolution order is strategy defaults, profile overrides, then source-set overrides.
  Stages 6-9 use uniform processing and separate override points.
- Java lineage includes class relationships and scoped value flows. Object identities,
  method calls, and interprocedural links can be approximate or unresolved.
- Conflicting same-schema SQL definitions fail; package-qualified procedure names
  remain distinct.
- Phase classes and default assets are bundled into the plugin jar. External consumers
  need no published phase modules.

## 4) Validation/fail-fast gates

- Direct-flow Schematron gate: `validateDirectFlows`.
- Stitch precheck gate: `verifyCallAppSqlInputs` fails if expected SQL index artifacts missing.
- VRE Java coverage gate: `verifyVreJavaLineageCoverage` is opt-in. It checks DSA
  java-lineage sections/roles; optional strict zero-flow enforcement uses
  `-PlineageFailOnZeroOperationalFlow=true` or `LINEAGE_FAIL_ON_ZERO_OPERATIONAL_FLOW=true`.

## 5) Operational behavior

- `syncLineageRepos`:
  - missing checkout: `git clone --branch <ref>`
  - existing checkout: `fetch --all --prune` -> `checkout <ref>` -> `pull --ff-only origin <ref>`
- `clean`: removes lineage stages `2..9`, preserves `1.parse`.
- `cleanAllLineage`: removes complete lineage build root, including `1.parse`.

## 6) Article update template

For each article chapter, keep this mapping:

| Narrative claim | Runtime anchor |
|---|---|
| stage name + objective | task name + phase folder |
| artifact type | exact file path pattern under build root |
| configuration option | precedence order + property/env key |
| quality gate | concrete fail-fast task and trigger |
| limitation/current scope | explicit constraint from registrar/resolver |
