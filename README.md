# Gradle Lineage Plugin (`org.flowdigger.lineage`)

![Conformance](https://img.shields.io/badge/Conformance-Check--All%20Passing-brightgreen)

[![Build](https://github.com/flowdigger/gradle-lineage-plugin/actions/workflows/ci.yml/badge.svg)](https://github.com/flowdigger/gradle-lineage-plugin/actions/workflows/ci.yml)
[![Release](https://github.com/flowdigger/gradle-lineage-plugin/actions/workflows/release.yml/badge.svg)](https://github.com/flowdigger/gradle-lineage-plugin/actions/workflows/release.yml)
[![Coverage CI](https://github.com/flowdigger/gradle-lineage-plugin/actions/workflows/coverage.yml/badge.svg)](https://github.com/flowdigger/gradle-lineage-plugin/actions/workflows/coverage.yml)
[![CodeQL](https://github.com/flowdigger/gradle-lineage-plugin/actions/workflows/codeql.yml/badge.svg)](https://github.com/flowdigger/gradle-lineage-plugin/actions/workflows/codeql.yml)
[![Dependency Check](https://github.com/flowdigger/gradle-lineage-plugin/actions/workflows/dependency-check.yml/badge.svg)](https://github.com/flowdigger/gradle-lineage-plugin/actions/workflows/dependency-check.yml)
[![SpotBugs Security](https://github.com/flowdigger/gradle-lineage-plugin/actions/workflows/spotbugs-security.yml/badge.svg)](https://github.com/flowdigger/gradle-lineage-plugin/actions/workflows/spotbugs-security.yml)
[![Dependabot](https://img.shields.io/badge/dependabot-enabled-025E8C?logo=dependabot)](https://github.com/flowdigger/gradle-lineage-plugin/security/dependabot)
[![Coverage](https://codecov.io/gh/flowdigger/gradle-lineage-plugin/graph/badge.svg?branch=main)](https://codecov.io/gh/flowdigger/gradle-lineage-plugin?branch=main)
[![Maven Central](https://img.shields.io/maven-central/v/org.flowdigger.gradle/gradle-lineage-plugin.svg)](https://search.maven.org/artifact/org.flowdigger.gradle/gradle-lineage-plugin)
[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Java](https://img.shields.io/badge/java-21+-green.svg)](https://www.oracle.com/java/)
[![Gradle](https://img.shields.io/badge/gradle-9.5+-blue.svg)](https://gradle.org/)

Canonical lineage pipeline plugin for SQL + Java repositories.

Pipeline contract:

```text
SOURCE -> SYNTAX -> SEMANTICS -> FLOW -> LINEAGE
```

Implemented as numbered phases:

```text
1.parse
2.observe
3.direct-flow
4.validate-direct-flow
5.merge
6.stitch
7.validate-lineage
8.export
9.publish
```

---

## What plugin does

Plugin wires deterministic lifecycle that:

1. parses SQL/Java sources
2. extracts semantic observations
3. derives direct flows
4. validates direct-flow contracts
5. merges and prepares stitch inputs
6. stitches canonical lineage
7. validates stitched lineage
8. exports GraphML/RDF/JSON (+ graph layout)
9. publishes artifacts

Internal wiring now split by responsibility:
- `LineageConventionsPlugin`: root-only apply + orchestration
- `LineageConfigResolver`: extension + property/env resolution and source-set validation
- `LineageRepoSyncTasks`: `syncLineageRepo*` and `syncLineageRepos`
- `LineagePipelineTasks`: phase orchestration only
- `LineagePipelineContext`: shared resolved phase context
- `pipeline/{1.parse..9.publish}`: multi-project phase modules, each with own `build.gradle` + `src/main` resources and registrar code
- `LineageGlobalTasks`: `clean`, `cleanAllLineage`, and `build -> publishLineage`

Test coverage:
- Gradle TestKit task-graph and clean-behavior tests
- XML smoke tests using `gradle-xml-plugin` XSpec/Schematron tasks for representative pipeline assets
- Lightweight TestKit fixtures use stub companion plugins. Packaged-consumer tests resolve real companion plugins and the assembled lineage jar from a temporary local Maven repository.

---

## Configure `lineagePipeline`

The example uses this checkout through `pluginManagement { includeBuild('<path-to-gradle-lineage-plugin>') }`.
Profile and stage features described here are not part of the previously published `1.0.0` release.

```groovy

plugins {
  id 'base'
  id 'org.flowdigger.lineage'
  id 'org.flowdigger.xml' version '1.0.1' apply false
  id 'org.flowdigger.antlr.plsql' version '1.0.1' apply false
  id 'org.flowdigger.antlr.java' version '1.0.1' apply false
  id 'org.flowdigger.ooxml' version '1.0.1' apply false
  id 'org.flowdigger.python' version '1.0.1' apply false
}

repositories {
  mavenCentral()
}

def gSampleSourceRoot = rootProject.file('build/source').absolutePath
def gSampleBuildRoot = rootProject.file('build/lineage').absolutePath
def gSampleArchitectureModelFile = rootProject.file('src/main/xml/architecture.xml').absolutePath

println("Sample lineage build root: ${gSampleBuildRoot}")
println("Sample source root: ${gSampleSourceRoot}")
println("Sample architecture model file: ${gSampleArchitectureModelFile}")

lineagePipeline {
  sourceRoot = gSampleSourceRoot
  buildRoot = gSampleBuildRoot
  architectureModelFile = gSampleArchitectureModelFile
  repos {
    repo {
      uri.set("https://github.com/flowdigger/gradle-lineage-plugin")
      ref.set('main')
      sourceSet('sql-sample') {
        parserPlugin.set("org.flowdigger.antlr.plsql")
        sourceDirectory.set(file('samples/java-plsql/src/main/sql'))
        schemas.set(['dsa'])
        includes.set(["**/*.sql"])
      }
      sourceSet('java-sample') {
        parserPlugin.set("org.flowdigger.antlr.java")
        sourceDirectory.set(file('samples/java-plsql/src/main/java'))
        includes.set(["**/*.java"])
      }
    }
  }
}
```

Use `buildRoot` for all phase outputs. `-PbuildRoot` overrides `LINEAGE_BUILD_ROOT`,
which overrides `lineagePipeline.buildRoot`; the default is `build/lineage-uniform`.
The former `lineageBuildRoot` DSL property and `-PlineageBuildRoot` are removed.

For SQL, `sourceSet.schemas` takes precedence over `lineagePipeline.schemaNames` as an
allowlist. With neither set, schema-qualified definitions or schema folders identify
domains. An unqualified definition uses its schema folder or the single unambiguous
configured schema; otherwise processing fails. Indexes are generated from observations,
including on the first run after repository sync.
Package routine overloads are distinguished by parameter types. Name-based indexes
combine their lineage, and calls to overloaded routines are marked approximate.
When one script creates or replaces the same view repeatedly, the last replacement
defines its observed lineage. For duplicate SQL definitions, observations are sorted
by source-set key and relative path in case-sensitive alphabetical (codepoint) order;
the last definition wins, with document order breaking ties within a file. Conflicting
definitions produce warnings identifying selected and discarded observations. Selection
applies before direct flows and indexes; it does not imply database deployment order.
Distinct package overload signatures are retained. If signed and unsigned definitions
share a name, only definitions of the last definition's signature kind from its file
are retained.

Use `schemaAliases` to map physical SQL schema names to logical domains. Names and
aliases are case-insensitive; names without an alias map to themselves. For example:

```groovy
lineagePipeline {
  schemaNames = ['dsa', 'buss']
  schemaAliases = [vortex_dsa1_owner: 'dsa', vortex_dsa2_owner: 'dsa',
                   vortex_buss_owner: 'buss']
}
```

Aliases apply to schema folders, SQL definitions, table references, and calls before
domain isolation. Multiple physical schemas may share a domain only when their objects
represent the same logical objects. Alias targets must be canonical names, not aliases.

Set `systemId` to emit typed stitching references (ADR-0014) on direct flows:

```groovy
lineagePipeline {
  systemId = 'orders'   // lowercase slug: [a-z0-9] with inner hyphens
}
```

With `systemId`, SQL and Java direct flows carry `kind` (`dataflow` or `call`) plus
`source-ref`/`target-ref` of form `urn:fd:<kind>:<systemId>:<namespace>:<path>`, e.g.
`urn:fd:table:orders:dsa:customer` or
`urn:fd:param:orders:java:com.x.Svc.save(com.x.Customer)#0`. Never derive it from repo or
source-set names. Without `systemId`, output is unchanged.

Java profiles accept flow catalogs (ADR-0016) and Java source sets accept ArchiMate
component names:

```groovy
lineagePipeline {
  profiles {
    profile('java') {
      strategy.set('java')
      catalogs.from(file('lineage/flow-catalog.xml'))
    }
  }
  repos {
    repo {
      sourceSet('app') {
        parserPlugin.set('org.flowdigger.antlr.java')
        component.set('app-api')                              // default component of flows
        packageComponents.set(['com.acme.batch': 'app-batch']) // longest package prefix wins
        includes.set(['**/*.java'])
      }
    }
  }
}
```

`mergeJavaFlowCatalog<SourceSet>` merges consumer catalogs over the built-in
`3.direct-flow/xml/java/flow-catalog.xml` into `3.direct-flow/java/<key>/flow-catalog.xml`.
A consumer rule with the same `id` replaces the built-in rule. Duplicate ids within one catalog,
unknown roles, malformed `method` patterns, and two rules matching the same calls with equal
`priority` fail the build. Rules have role `entry`, `source`, `sink`, `passthrough`,
`sql-carrier`, `proc-call`, or `ignore`; `method` is `Owner.name(args)` where `name` may list
alternatives (`trim|strip`) and `args` is `*`, empty, or a list ending in `*`. Matching uses owner,
name, and arity. Java direct flows carry `component` when one applies.

Java observation (`2.observe`) records semantic facts used by later stages: a `types` section
per file (kind, `extends`/`implements`, annotations with attribute values, record components,
fields with constant `value`), method `return-type`/`static`/annotations, parameter annotations,
call `receiver-call` for chained receivers, and argument `value` for compile-time constant
strings (literals, text blocks, `+` concatenation, `static final` fields). Record accessors and
Lombok `@Data`/`@Getter`/`@Setter`/`@Value` accessors are emitted as synthetic methods
(`synthetic="record|lombok"`); explicit methods win. Constructors are not yet observed.
`javaflow-merge` unions `types` from own and external observations.

With a flow catalog, Java derivation (`3.direct-flow`) adds catalog-driven flows, each
tagged with `catalog-rule`:

| Rule role | Emitted flows |
|-----------|---------------|
| `entry` | `entry|<channel>|<label>` → method (`kind=call`) and → each parameter; HTTP labels are `VERB /class-path/method-path`; ref `urn:fd:entry:<sys>:<channel>:<label>` |
| `passthrough` | `from` (receiver, args, `arg:N`) → `to` (return, receiver) |
| `sql-carrier` | constant SQL (literal, text block, concatenation, `static final`, local initializer) is analyzed: INSERT/UPDATE bind arguments → `<schema>.<table>.<column>` (`precision=column`) plus column → table `contained-in` (`precision=coarse`); MERGE/DELETE/unmapped binds → table (`coarse`); SELECT tables → call result (`sql-read`); `begin x; end;`, `{call x}`, `call x` → `proc-call` to `urn:fd:routine:<sys>:<schema>:<name>` |
| `proc-call` | constant routine name argument → `proc-call` |
| `sink` / `source` | arguments → `java|<type>|sink`; `source|<rule>` → call result |
| `ignore` | nothing |

Resolved internal calls add method-level `invokes-method` call flows; record/Lombok accessors
add `receiver-field` flows (receiver → accessed field). Chained calls resolve their owner from
the inner call's return type. Unqualified SQL objects use the source set's first
`sqlSchemaNames` entry. Non-constant SQL, unparsed SQL and external calls without a rule yield
`<diagnostic code="dynamic-sql|dynamic-routine|unparsed-sql|unmodeled-call">` in the Java direct
flow file. SQL direct flows carry `routine-ref` (enclosing procedure) when `systemId` is set, so
Java `proc-call` targets meet the SQL statements of that routine.

Calls on interfaces or abstract types resolve via class-hierarchy analysis (CHA): when the
declared type has no method body, all implementors' methods become callees; an `@Primary`
implementor narrows the set. Inherited supertype methods resolve too.

After `mergeDirectFlows`, `computeLineageReachability` (asset `mergeDirectFlows.reachability`,
`5.merge/xsl/lineage-reachability.xsl`) closes every `entry` flow over the merged graph
(refs, else legacy ids; SQL statements also hang off their `routine-ref`) into
`5.merge/lineage-reachability.xml`:

```xml
<lineage-reachability max-rounds="1000">
  <entry key="urn:fd:entry:example:http:POST%20/customers" name="POST /customers" rounds="7">
    <reaches key="urn:fd:table:example:dsa:raw_customer" kind="table"/>
  </entry>
</lineage-reachability>
```

`lineagePipeline.reachabilityMaxRounds` (default `1000`, must be ≥ 1) bounds the BFS per entry;
exceeding it fails with `fd:closure-budget`.

`syncLineageRepos` clones/updates configured repositories under `sourceRoot` before parse tasks. For existing checkouts, it fetches remotes, checks out configured `ref`, then runs fast-forward `git pull` from remote.

When `ref.set(...)` is omitted, lineage repo `ref` is resolved with precedence:
1. `-PlineageRepoRef=<ref>` (or legacy `-PlineageSampleRef=<ref>`)
2. `LINEAGE_REPO_REF` (or legacy `LINEAGE_SAMPLE_REF`)
3. current git branch (`git rev-parse --abbrev-ref HEAD`)
4. fallback `main`

During `syncLineageRepo*` tasks, plugin logs selected branch source in lifecycle output.

---

## Profiles and stage overrides

Stages through `mergeDirectFlows` use a profile per source set. Built-in profiles
`java`, `plsql`, `tsql`, and `config` select the corresponding strategy. When
`profile` is omitted, the final segment of `parserPlugin` selects it. Configuration
sources set `profile` to `config` and need no parser plugin. Unknown profiles,
strategies, stage names, and asset keys fail during configuration.
For Java, PL/SQL, and T-SQL, `parserPlugin` accepts either full plugin ID
(`org.flowdigger.antlr.plsql`) or short form (`plsql`).

Profiles may precede or follow `repos`, or be configured by an applied Gradle script.
Strategy defaults are overridden by profile settings, then by source-set settings:

```groovy
tasks.register('prepareJavaMetadata')

lineagePipeline {
  repos {
    repo {
      uri.set('https://example.invalid/repository.git')
      ref.set('main')
      sourceSet('app') {
        parserPlugin.set('org.flowdigger.antlr.java') // selects profile 'java'
        sourceDirectory.set('.')
        includes.set(['src/main/**/*.java'])
      }
      sourceSet('database') {
        parserPlugin.set('org.flowdigger.antlr.plsql')
        profile.set('plsql')
        sourceDirectory.set('database')
        schemas.set(['alpha', 'beta'])
        includes.set(['**/*.sql'])
      }
      sourceSet('config') {
        profile.set('config')
        sourceDirectory.set('configuration')
        includes.set(['**/*.xml'])
      }
    }
  }
  profiles {
    profile('java') {
      stages {
        stage('deriveDirectFlows') {
          dependsOn('prepareJavaMetadata')
          stylesheet('directFlow', defaults.file('3.direct-flow/xsl/direct-flow-java-merged.xsl'))
        }
      }
    }
    profile('plsql') {
      stages {
        stage('mergeDirectFlows') {
          stylesheet('callTree', file('src/main/xsl/my-call-tree.xsl'))
        }
      }
    }
    profile('my-java') { strategy.set('java') }
  }
  stages {
    stage('stitchLineage') {
      stylesheet('generateApps', file('src/main/xsl/my-call-app.xsl'))
    }
  }
}
```

Changing a built-in profile retains its other defaults. A custom profile must set
`strategy`. Java, PL/SQL, and T-SQL strategies require their matching parser plugin.
The uniform `stitchLineage` `generateApps` override takes precedence over the
legacy `appSticherStylesheet` setting.

Use `dependsOn` to add prerequisites. Use `replaceWith` to replace a stage with a
task name, task path, `Task`, or `TaskProvider`. Declare the output provider so the
next stage can consume it:

```groovy
def parsed = layout.buildDirectory.dir('custom/java-ast')
def myParser = tasks.register('myParser') {
  outputs.dir(parsed)
  doLast { parsed.get().asFile.mkdirs() /* write parser output here */ }
}
lineagePipeline.profiles {
  profile('java') {
    stages {
      stage('parseLineageSources') {
        replaceWith(myParser)
        outputDirectory.set(parsed)
      }
    }
  }
}
```

Every replacement in stages 1-5 declares `outputDirectory`; uniform
`stitchLineage`, `exportGraphML`, and `exportRDF` declare `outputFile`;
`validateLineage`, `exportLineageArtifacts`, and `publishLineage` declare
`outputDirectory`. Missing outputs fail. Source-set SQL merge replacements also
produce `sql-index/{call-tree,procedure,table-index}.<schema>.{xml,xir}` in their
output directory. Replacement tasks cannot also specify assets or parameters
that would be ignored. SQL observation replacements still pass through domain
normalization.

`parameter('name', value)` configures the stage's primary task; use
`parameter('subtask::name', value)` for an auxiliary transform. Source-stage
subtask names are `normalizeDomain`, `filterDefinitions`, `mergeJava`, and `collect` where applicable;
uniform subtask names are `generateApps`, `postProcessApps`, `json`,
`appGraphML`, `appRDF`, `layout`, and `appJson`. Parameters on XSLT/XQuery tasks
are passed to the transform; parameters on other tasks set matching task properties.
Configure parser paths with the source set's `sourceDirectory` and the stage's
`outputDirectory`, not task parameters. Parser `targetExtension` accepts `.xir` or
an extension ending in `.xml`; both formats feed the built-in observation stages.
Built-in lineage Java and SQL parsers default to `.xir`; the standalone Java
parser plugin still defaults to `.xml`. To retain XML in lineage, set
`parameter('targetExtension', '.xml')` on the Java `parseLineageSources` stage.
On format changes, manifest-owned obsolete ASTs are pruned. Older unowned ASTs
are left untouched and ignored by built-in Java observations when their extension
does not match the selected parser format. Replacement parsers retain their
existing XML/XIR input contract.
Java, PL/SQL, and T-SQL parsers default to `force = false`, reusing existing
ASTs when their source files have not changed. Set
`parameter('force', true)` on `parseLineageSources` to reparse all selected
files whenever the parser task executes; Gradle may still consider the task
up-to-date on later builds.
With a shared ANTLR parser version that supports interrupted-run resume, SQL
parsing also reuses newer nonempty ASTs after an interrupted or failed run,
even if parser state is missing. Changing formatting or parser settings does
not force those ASTs to be regenerated; use `force = true` and
`--rerun-tasks` for a consistent full reparse. Existing nonempty partial ASTs
from older parser versions cannot be detected; remove or regenerate suspect
files. Consumers must resolve the updated shared ANTLR parser dependency for
this behavior.
SQL parsers log individual parse failures and continue by default; failed inputs
produce no AST or downstream flow. Set `parameter('failOnError', true)` to fail
the build instead.

### XIR formatting defaults

With lineage and companion plugins at version `1.1.2`, set the default once:

```groovy
lineagePipeline {
  defaults {
    xirOutputFormat.set('beautified') // also accepts a Provider<String>
  }
  profiles {
    profile('plsql') {
      stages {
        stage('extractLineageObservations') {
          taskProperty('normalizeDomain::outputFormat', 'compact')
        }
      }
    }
  }
}
```

Accepted values are `compact` and `beautified` (case-insensitive). An unset global
default preserves existing task conventions. The global default affects `.xir`
outputs only, not XML, JSON, GraphML or RDF.

Precedence is existing task convention, global default, profile stage, then
source-set stage. Within one scope, a qualified target overrides an unqualified
`taskProperty('outputFormat', ...)`; an unqualified source-set setting overrides
even qualified settings inherited from its profile. Explicit Gradle task property
assignments still take precedence over these conventions.

Format task properties are supported on parser and observation source stages.
SQL observations additionally support `normalizeDomain::outputFormat` and
`filterDefinitions::outputFormat`. The uniform `stitchLineage` stage accepts only
`postProcessApps::outputFormat`. Unsupported properties/targets and ignored
replacement settings fail during configuration. Replacement tasks control their
own serialization. Config sources retain their own transform/output conventions.

Legacy parser `parameter('outputFormat', ...)` remains supported, but cannot be
combined with `taskProperty('outputFormat', ...)` in the same scope. On XSLT and
XQuery tasks, `parameter('outputFormat', ...)` remains a stylesheet/query
parameter, not a serialization setting.

Full multiline indentation is enabled only for audited built-in SQL/Java AST
and observation pipelines. SQL extraction emits element/attribute observations;
Java extraction, including `java-values-extract.xsl`, likewise emits structured
facts with values in attributes. Normalization/selection and Java collection
consumers discard structural whitespace; SQL filtering removes indentation only
within known element-only observation containers.

Custom assets, transforms or stage replacements make the source pipeline's
provenance unknown. Such pipelines, document/OOXML conversion and stitched
identity output stay compact and log a task-specific warning when beautification
is requested. Format overrides cannot enable structural indentation at these
boundaries. No declaration marker or global reader whitespace stripping is added:
ordinary XIR readers continue to see indentation as text. Consumers decide which
whitespace is significant.

For local release verification, put `mavenLocal()` before remote repositories in
`pluginManagement.repositories`. The lineage build also checks Maven local first
for dependencies. Publish changed companion plugins before lineage, using the
same isolated repository throughout:

```shell
./gradlew publishToMavenLocal -Dmaven.repo.local=/absolute/path/to/isolated-maven
```

To verify existing checkouts without synchronizing repositories or overwriting
normal outputs, run the consumer with its separate test root:

```shell
./gradlew extractLineageObservations -x syncLineageRepos --offline \
  -Dmaven.repo.local=/absolute/path/to/isolated-maven \
  -PbuildRoot=/absolute/path/to/isolated-output
```

### Asset keys

Use `stylesheet`, `schema`, `query`, or `asset` with the following keys:

| Scope and stage | Keys |
|---|---|
| Source `extractLineageObservations` | `observe` (Java/SQL), `normalizeDomain` (SQL), `configuration` (config) |
| Source `deriveDirectFlows` | `directFlow`; Java also `mergeJava`, `seed` |
| Source `validateDirectFlows` | `collect`, `seed`, `schema` |
| Source `mergeDirectFlows` | `collect`, `seed`, `merge`; SQL also `tableIndex`, `procedureIndex`, `callTree`, `tableSeed`, `procedureSeed`, `callTreeSeed`, `indexCoordinator` |
| Uniform `extractLineageObservations` | `implicitConfiguration`, `docTables` |
| Uniform `validateDirectFlows` | `collect`, `seed`, `schema` |
| Uniform `mergeDirectFlows` | `collect`, `seed`, `merge` |
| Uniform `stitchLineage` | `generateApps`, `postProcessApps`, `stitchLineage` |
| Uniform `validateLineage` | `schema` |
| Uniform `exportGraphML`, `exportRDF` | `stylesheet` |
| Uniform `exportLineageArtifacts` | `json`, `appGraphML`, `appRDF`, `layoutScript`, `appJsonScript`, `requirements` |

Uniform entries for `extractLineageObservations`, `validateDirectFlows`, and
`mergeDirectFlows` customize aggregate assets only. Configure task replacements,
parameters, and outputs for those stages per profile or source set. All source
sets contributing to the same SQL schema must use compatible index assets.

### Configuration and architecture

Configuration sources use XSLT by default. To use XQuery, configure the observation
stage with `transform.set('xquery')` and `query('configuration', file('config.xq'))`.
Each source is transformed independently; colliding output paths fail. With no
explicit config source set, `${sourceRoot}/configuration` remains the implicit
input. Supply a custom transform when configuration is already in the desired form.

`architectureModelFile` normally points to an already-converted model. Set
`architecture { inputFormat.set('archimate-exchange') }` to convert ArchiMate
Open Exchange XML with the bundled stylesheet; override it with
`architecture.stylesheet.set(...)`. `architecture.dependsOn(...)` can prepare an
input from a native `.archimate` model using an external task.

The default app stitcher interprets application components, database calls,
schema indexes, and distribution metadata. A distribution can reference a
transformed configuration class:

```xml
<distribution-definition>
  <class class-code="MOVE" source-schema="alpha" target-schema="beta">
    <transfer source-table="output" target-table="input"/>
  </class>
</distribution-definition>
```

Each SQL schema is an isolated sub-domain: SQL call trees, table/procedure
indexes, and direct flows do not cross schemas. The uniform stitcher connects
domains only through explicit architecture/configuration declarations, preserves
their evidence, and marks missing endpoints `UNRESOLVED`. Same-schema definitions
across repositories are merged; conflicting definitions fail.
An unconfigured single call qualifier may mean a package or an external schema.
It is reported as ambiguous; a matching same-domain package call is marked
`APPROXIMATE` in the call tree. Use an explicit schema-qualified package call to
remove that ambiguity.

General validation is enabled by default. Project-specific VRE Java coverage is
opt-in with `verifyVreJavaLineageCoverage = true` or
`-PverifyVreJavaLineageCoverage=true`.

---

## Lifecycle tasks

Run phase chain tasks from root project:

```bash
./gradlew parseLineageSources
./gradlew extractLineageObservations
./gradlew deriveDirectFlows
./gradlew validateDirectFlows
./gradlew mergeDirectFlows
./gradlew stitchLineage
./gradlew validateLineage
./gradlew exportGraphML
./gradlew exportRDF
./gradlew exportLineageArtifacts
./gradlew publishLineage
```

Full pipeline:

```bash
./gradlew build
```

Task graph only:

```bash
./gradlew -m publishLineage
```

Release to Maven Central:

```bash
./gradlew clean packageCentralBundle
```

Skip validation guards (local diagnostics only):

```bash
./gradlew publishLineage -PskipLineageValidations=true
```

or

```bash
SKIP_LINEAGE_VALIDATIONS=true ./gradlew publishLineage
```

---

## Phase contracts

| Phase | Main objective | Key outputs |
|---|---|---|
| `1.parse` | Parse syntax only | `1.parse/sql/*/ast`, `1.parse/java/*/ast` |
| `2.observe` | Extract semantic observations | `2.observe/{sql,java,configuration,ooxml}` |
| `3.direct-flow` | Derive immediate `source -> operation -> target` flow | `3.direct-flow/{sql,java}` |
| `4.validate-direct-flow` | Schematron validation (fail-fast) | `4.validate-direct-flow/direct-flows.xml` + reports |
| `5.merge` | Merge validated flows; generate SQL index contract | `5.merge/direct-flows.merged.xml`, `5.merge/sql-index/*` |
| `6.stitch` | Build canonical stitched lineage | `6.stitch/stitched-lineage.xml` + app glue artifacts |
| `7.validate-lineage` | Validate stitched lineage | `7.validate-lineage/*` |
| `8.export` | Produce projections + layout | `8.export/{graphml,rdf,json,graph}` + app projections |
| `9.publish` | Package final artifacts | `9.publish/artifacts` |

---

## Narrative sync contract

For keeping article narrative in lockstep with implementation details, use:

`NARRATIVE-RUNTIME-CONTRACT.md`

It captures runtime-truth for phase outputs, precedence rules, constraints, validation gates, and operations behavior.

---

## Default assets (stylesheets, Schematron, seeds, Python)

All default pipeline assets ship inside the plugin jar. On first use they are extracted to
`<rootProject>/.gradle/lineage-assets/<content-hash>/` with the original relative layout,
so `xsl:include`/`xsl:import` between defaults keeps working.

Reference them by logical path `<phase>/<kind>/<file>` (kinds: `xsl`, `schematron`, `xml`, `python`):

```groovy
lineagePipeline {
  // Provider<RegularFile>; accepted directly by path properties
  appSticherStylesheet = defaults.file('6.stitch/xsl/call-app.xsl')
}

// Directory provider, e.g. as import base for custom stylesheets
def sqlXsl = lineagePipeline.defaults.dir('2.observe/xsl/sql')

// List all available logical paths
println lineagePipeline.defaults.list()
```

Unknown paths fail with the list of available assets.

Extend a default instead of copying it: generate a small wrapper that imports the default and includes your overrides. Included templates win over imported templates. The extracted path contains a content hash that changes on plugin upgrade, so never hard-code it:

```groovy
def callAppDefault = lineagePipeline.defaults.file('6.stitch/xsl/call-app.xsl').get().asFile
def callAppWrapper = layout.buildDirectory.file('lineage-xsl/call-app.xsl').get().asFile
callAppWrapper.parentFile.mkdirs()
callAppWrapper.text = """<xsl:stylesheet version="3.0" xmlns:xsl="http://www.w3.org/1999/XSL/Transform">
  <xsl:import href="${callAppDefault.toURI()}"/>
  <xsl:include href="${file('src/main/xsl/call-app-overrides.xsl').toURI()}"/>
</xsl:stylesheet>
"""

lineagePipeline {
  appSticherStylesheet = callAppWrapper
}
```

Asset root precedence:
1. `-PlineagePluginPipelineRoot=<plugin>/pipeline` or `LINEAGE_PLUGIN_PIPELINE_ROOT` (plugin source checkout)
2. included build of this plugin (`includeBuild('../gradle-lineage-plugin')`)
3. legacy `<rootProject>/build-logic/pipeline` when present
4. packaged assets (default for published plugin)

Run with `--info` to log the selected asset root.

---

## `2.observe` organization

`2.observe` keeps one lifecycle registrar and organizes internals by language/domain:

- Groovy registrars:
  - `step2/Step2ObserveTasksRegistrar.groovy` (lifecycle aggregation only)
  - `step2/sql/*`, `step2/java/*`, `step2/config/*`, `step2/docs/*`
- Stylesheets:
  - `src/main/xsl/sql`
  - `src/main/xsl/java`
  - `src/main/xsl/config`
  - `src/main/xsl/docs`
  - `src/main/xsl/common`

External task names and output contracts remain stable (`observeSql*`, `observeJava*`, `extractLineageObservations`, `2.observe/...`).

---

## SQL + Java contract

- Canonical direct-flow and stitched lineage include SQL and Java flows:
  - `4.validate-direct-flow/direct-flows.xml`
  - `5.merge/direct-flows.merged.xml`
  - `6.stitch/stitched-lineage.xml`
- `call-app.xsl` consumes `call-tree.{schema}`, `procedure.{schema}`, and
  `table-index.{schema}` indexes in XML or XIR.
- Java flows include class calls/instantiations and scoped field, parameter, local,
  argument, and return relationships. Object identity and interprocedural resolution
  are conservative; uncertain relationships carry `APPROXIMATE` or `UNRESOLVED`.
- With `systemId`, stitching joins on equal `source-ref`/`target-ref`, including Java↔SQL
  joins. Ref joins never mix relation kinds (`dataflow` with `call`) and report
  `evidence-kind="typed-ref-<kind>"`. Hops without refs (call results, literals,
  unresolved values) fall back to legacy endpoint matching. Merge promotes `table` refs to
  `view` refs when a view definition for that object is observed.
- Per-processor app outputs are exported from `lineage/app/xir` during `8.export`.

---

## Clean behavior

```bash
./gradlew clean
```

Removes `2.observe` through `9.publish` and keeps `1.parse` (expensive parse cache).

Managed batch stages record generated files under `1.parse/.lineage-managed` and
remove recorded outputs when their inputs disappear. Existing outputs from before
these manifests were introduced are not owned and cannot be pruned safely. On
upgrade, run `cleanAllLineage` once or remove obsolete outputs manually. Replacement
tasks manage their own outputs. A source directory missing on the first run fails;
if a previously processed directory disappears, its recorded outputs are pruned.

Full wipe including parse:

```bash
./gradlew cleanAllLineage
```

---

## Troubleshooting

**Missing SQL index files during `generateApps`**  
Run:

```bash
./gradlew buildSqlIndicesForStitch
```

Check:

```text
build/lineage-uniform/5.merge/sql-index
```

**Observe phase fails on docs/config inputs**  
Check source paths and configuration transform input format. Empty configuration
directories produce no configuration observations.

**Configuration cache cannot be reloaded**

`org.flowdigger.ooxml` version `1.0.1` retains JAXB state in its canonicalization
tasks, which prevents Gradle from reloading the configuration cache when those
tasks are in the graph, even with no documents. Run with
`--no-configuration-cache` until a compatible OOXML plugin is available. Do not
exclude the document tasks if documents may be produced during the build.

**Long parse times / memory pressure**  
Tune parser concurrency in conventions plugin:

```text
pipeline/1.parse/src/main/groovy/org/flowdigger/gradle/lineage/pipeline/step1/Step1ParseTasksRegistrar.groovy
```
