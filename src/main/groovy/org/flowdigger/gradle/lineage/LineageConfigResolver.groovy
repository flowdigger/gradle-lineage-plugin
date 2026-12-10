package org.flowdigger.gradle.lineage

import org.gradle.api.GradleException
import org.gradle.api.Project

class LineageConfigResolver {
    private static final List<String> STRATEGIES = LineageProfiles.BUILT_IN_STRATEGIES + ['custom']

    static Map<String, Object> resolve(Project project, LineagePipelineExtension ext) {
        if (ext.defaults?.xirOutputFormat?.present) {
            LineageStageContracts.outputFormat(ext.defaults.xirOutputFormat, 'defaults.xirOutputFormat')
        }
        def parseBool = { Object v ->
            def s = (v ?: '').toString().trim().toLowerCase()
            s in ['1', 'true', 'yes', 'y', 'on']
        }
        def sourceRoot = (ext.sourceRoot ?: project.rootProject.projectDir.parentFile.absolutePath).toString()
        def buildRoot = resolveBuildRoot(project, ext)
        def skipValidations = parseBool(project.findProperty('skipLineageValidations') ?: project.providers.environmentVariable('SKIP_LINEAGE_VALIDATIONS').orNull ?: ext.skipLineageValidations)
        def verifyVreOverride = project.findProperty('verifyVreJavaLineageCoverage')
        def verifyVreJavaLineageCoverage = parseBool(verifyVreOverride != null ? verifyVreOverride : ext.verifyVreJavaLineageCoverage)
        def schemaAliases = normalizeSchemaAliases(ext.schemaAliases)
        def systemId = normalizeSystemId(ext.systemId)
        def reachabilityMaxRounds = (ext.reachabilityMaxRounds ?: 1000) as Integer
        if (reachabilityMaxRounds < 1) {
            throw new GradleException("lineagePipeline.reachabilityMaxRounds must be positive, got ${reachabilityMaxRounds}.")
        }
        def legacySchemaNames = canonicalSchemaNames(ext.schemaNames as List<?>, schemaAliases, false)
        def architectureModelFile = (ext.architectureModelFile ?: "${sourceRoot}/architecture/vortex-archimate-risk.xml").toString()
        def architectureProcessedFile = (ext.architectureProcessedFile ?: "${buildRoot}/6.stitch/architecture/${new File(architectureModelFile).name}").toString()
        def architectureInputFormat = (ext.architecture.inputFormat.get() ?: 'model').trim()
        if (!(architectureInputFormat in ['model', 'archimate-exchange'])) {
            throw new GradleException("Unknown architecture input format '${architectureInputFormat}'. Available: model, archimate-exchange")
        }
        LineageStageContracts.validateUniform(ext.stages.items)
        def appSticherStylesheet = normalizeOptionalFilePath(project,
                project.findProperty('appSticherStylesheet')
                        ?: project.providers.environmentVariable('APP_STICHER_STYLESHEET').orNull
                        ?: ext.appSticherStylesheet,
                'appSticherStylesheet')
        def stitcherOverridden = ext.stages.items.stitchLineage?.assets?.containsKey('generateApps')
        if (!stitcherOverridden && appSticherStylesheet != null && !new File(appSticherStylesheet).exists()) {
            throw new GradleException("Configured appSticherStylesheet does not exist: ${appSticherStylesheet}")
        }
        def repos = ext.repos.items ?: []
        if (repos.isEmpty()) {
            throw new GradleException("lineagePipeline.repos must contain at least one repo { ... } entry.")
        }
        def defaultRepoRef = resolveDefaultRepoRef(project)

        def repoConfigs = repos.collect { RepoConfig repo ->
            def uri = repo.uri.get()?.toString()?.trim()
            if (!uri) {
                throw new GradleException("Each lineagePipeline repo must set uri.")
            }
            def configuredRef = repo.ref.get()?.toString()?.trim()
            def ref = configuredRef ?: defaultRepoRef.value
            def refSource = configuredRef ? "repo.ref" : defaultRepoRef.source
            def repoName = deriveRepoName(uri)
            def repoDir = new File(sourceRoot, repoName)

            if (repo.sourceSets.isEmpty()) {
                throw new GradleException("Repo ${uri} must define at least one sourceSet(...).")
            }

            def sourceSets = repo.sourceSets.collect { SourceSetConfig sourceSet ->
                def sourceSetName = sourceSet.name?.trim()
                if (!sourceSetName) {
                    throw new GradleException("sourceSet name must be non-empty.")
                }

                def parserPlugin = normalizeParserPlugin(sourceSet.parserPlugin.get())
                def profileName = sourceSet.profile.get()?.toString()?.trim()
                if (!profileName && parserPlugin) {
                    profileName = parserPlugin.tokenize('.').last()
                }
                if (!profileName) {
                    throw new GradleException("sourceSet '${sourceSetName}' must set profile or parserPlugin.")
                }
                def profile = ext.profiles.items[profileName]
                if (profile == null) {
                    throw new GradleException("Unknown lineage profile '${profileName}' for sourceSet '${sourceSetName}'. Available: ${ext.profiles.items.keySet().sort().join(', ')}")
                }
                def strategy = profile.strategy.get()?.toString()?.trim()
                if (!(strategy in STRATEGIES)) {
                    throw new GradleException("Profile '${profileName}' must select a supported strategy. Available: ${STRATEGIES.join(', ')}")
                }
                if (strategy in ['java', 'plsql', 'tsql']) {
                    def expectedPlugin = "org.flowdigger.antlr.${strategy}"
                    if (parserPlugin != expectedPlugin) {
                        throw new GradleException("Profile '${profileName}' uses strategy '${strategy}', which requires parserPlugin '${expectedPlugin}' for sourceSet '${sourceSetName}'.")
                    }
                }

                def includes = (sourceSet.includes.get() ?: []).collect { it.toString() }.findAll { !it.isBlank() }
                if (includes.isEmpty()) {
                    throw new GradleException("sourceSet '${sourceSetName}' must provide includes.")
                }

                def sourceDirectoryRaw = sourceSet.sourceDirectory.get()
                if (sourceDirectoryRaw == null) {
                    throw new GradleException("sourceSet '${sourceSetName}' must set sourceDirectory.")
                }
                def sourceDirectoryRelative = normalizeSourceDirectory(project, sourceDirectoryRaw)
                def parserKind = strategy
                def stages = LineageStages.SOURCE_STAGES.collectEntries { stageName ->
                    [(stageName): LineageStage.combine(stageName, profile.stages.items[stageName], sourceSet.stages.items[stageName])]
                }
                LineageStageContracts.validateSource(strategy, sourceSetName, stages)
                def configuredSchemas = canonicalSchemaNames(sourceSet.schemas.get() as List<?>, schemaAliases, true)
                def derivedSchemas = isSqlParserKind(parserKind)
                        ? canonicalSchemaNames(deriveSchemaNames(new File(repoDir, sourceDirectoryRelative)), schemaAliases, false)
                        : []
                def effectiveSqlSchemas = configuredSchemas
                        ? configuredSchemas
                        : (derivedSchemas ? derivedSchemas : legacySchemaNames)
                def sqlSchemaNames = normalizeSchemaNames(effectiveSqlSchemas, false)
                def catalogFiles = (profile.catalogs.get() ?: []).collect { catalog ->
                    def file = project.file(catalog)
                    if (!file.isFile()) {
                        throw new GradleException("Profile '${profileName}' flow catalog does not exist: ${file}")
                    }
                    file.absolutePath
                }
                def component = sourceSet.component.get()?.toString()?.trim() ?: ''
                def packageComponents = (sourceSet.packageComponents.get() ?: [:]).collectEntries { pkg, comp ->
                    def packageName = pkg?.toString()?.trim()
                    def componentName = comp?.toString()?.trim()
                    if (!(packageName ==~ /[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)*/) || !componentName) {
                        throw new GradleException("sourceSet '${sourceSetName}' packageComponents entry '${pkg}' -> '${comp}' must map a Java package to a non-empty component.")
                    }
                    [(packageName): componentName]
                }

                [
                        name: sourceSetName,
                        parserPlugin: parserPlugin,
                        parserKind: parserKind,
                        profile: profileName,
                        strategy: strategy,
                        stages: stages,
                        includes: includes,
                        sourceDirectoryRelative: sourceDirectoryRelative,
                        sourceDirectoryAbsolute: new File(repoDir, sourceDirectoryRelative).absolutePath,
                        sqlSchemaNames: sqlSchemaNames,
                        catalogFiles: catalogFiles,
                        component: component,
                        packageComponents: packageComponents,
                        configuredSqlSchemas: configuredSchemas ?: legacySchemaNames,
                        schemaAliases: schemaAliases,
                        repoName: repoName,
                        repoUri: uri,
                        repoRef: ref,
                        repoRefSource: refSource,
                        repoDirectory: repoDir.absolutePath
                ]
            }

            [
                    name: repoName,
                    uri: uri,
                    ref: ref,
                    refSource: refSource,
                    directory: repoDir.absolutePath,
                    sourceSets: sourceSets
            ]
        }

        def allSourceSets = repoConfigs.collectMany { it.sourceSets }
        def duplicateNames = allSourceSets.countBy { it.name }
        allSourceSets.each { sourceSet ->
            sourceSet.key = duplicateNames[sourceSet.name] > 1 ? "${sourceSet.repoName}__${sourceSet.name}".toString() : sourceSet.name
        }
        def duplicateKeys = allSourceSets.countBy { it.key }.findAll { key, count -> count > 1 }.keySet()
        if (!duplicateKeys.isEmpty()) {
            throw new GradleException("Duplicate lineage source sets within a repository: ${duplicateKeys.join(', ')}")
        }
        def duplicateSuffixes = allSourceSets.countBy { LineageTaskNames.toTaskSuffix(it.key.toString()) }
                .findAll { suffix, count -> !suffix || count > 1 }.keySet()
        if (!duplicateSuffixes.isEmpty()) {
            throw new GradleException("Lineage source set names produce conflicting task suffixes: ${duplicateSuffixes.join(', ')}")
        }
        def sqlSourceSets = allSourceSets.findAll { it.parserKind in ['plsql', 'tsql'] }
        def javaSourceSets = allSourceSets.findAll { it.parserKind == 'java' }
        def configSourceSets = allSourceSets.findAll { it.parserKind == 'config' }
        def schemaNames = normalizeSchemaNames(sqlSourceSets.collectMany { it.sqlSchemaNames as List<?> }, false)
        if (schemaNames.isEmpty()) {
            schemaNames = legacySchemaNames
        }

        return [
                sourceRoot: sourceRoot,
                buildRoot: buildRoot,
                skipValidations: skipValidations,
                verifyVreJavaLineageCoverage: verifyVreJavaLineageCoverage,
                systemId: systemId,
                reachabilityMaxRounds: reachabilityMaxRounds,
                schemaNames: schemaNames,
                schemaPat: "{${schemaNames.join(',')}}",
                repos: repoConfigs,
                sourceSets: allSourceSets,
                sqlSourceSets: sqlSourceSets,
                javaSourceSets: javaSourceSets,
                configSourceSets: configSourceSets,
                sqlEnabled: !sqlSourceSets.isEmpty(),
                javaEnabled: !javaSourceSets.isEmpty(),
                tsqlEnabled: sqlSourceSets.any { it.parserKind == 'tsql' },
                plsqlEnabled: sqlSourceSets.any { it.parserKind == 'plsql' },
                javaSourceSetNames: javaSourceSets.collect { it.key },
                architectureModelFile: architectureModelFile,
                architectureProcessedFile: architectureProcessedFile,
                architectureInputFormat: architectureInputFormat,
                architecture: ext.architecture,
                uniformStages: ext.stages.items,
                appSticherStylesheet: appSticherStylesheet
        ]
    }

    static String normalizeSystemId(Object value) {
        if (value == null) return ''
        def systemId = value.toString().trim()
        if (systemId.isEmpty()) return ''
        if (!(systemId ==~ /[a-z0-9]([a-z0-9-]*[a-z0-9])?/)) {
            throw new GradleException("lineagePipeline.systemId '${systemId}' must be a lowercase slug of letters, digits and inner hyphens.")
        }
        systemId
    }

    static String resolveBuildRoot(Project project, LineagePipelineExtension ext) {
        def defaultBuildRoot = (ext.buildRoot
                ?: project.layout.buildDirectory.dir('lineage-uniform').get().asFile.absolutePath).toString()
        return (project.findProperty('buildRoot')
                ?: project.providers.environmentVariable('LINEAGE_BUILD_ROOT').orNull
                ?: defaultBuildRoot)
                .toString()
    }

    private static boolean isSqlParserKind(String parserKind) {
        parserKind in ['plsql', 'tsql']
    }

    private static String normalizeParserPlugin(Object value) {
        def parserPlugin = value?.toString()?.trim()
        if (parserPlugin in ['java', 'plsql', 'tsql']) {
            return "org.flowdigger.antlr.${parserPlugin}"
        }
        parserPlugin
    }

    private static String normalizeSourceDirectory(Project project, Object rawSourceDirectory) {
        if (rawSourceDirectory instanceof File) {
            def fileValue = rawSourceDirectory as File
            if (!fileValue.isAbsolute()) {
                return fileValue.path
            }
            def projectRoot = project.rootProject.projectDir.absoluteFile.toPath().normalize()
            def sourcePath = fileValue.absoluteFile.toPath().normalize()
            if (sourcePath.startsWith(projectRoot)) {
                return projectRoot.relativize(sourcePath).toString()
            }
            return fileValue.absolutePath
        }
        def text = rawSourceDirectory.toString()
        if (!text?.trim()) {
            throw new GradleException("sourceDirectory value cannot be blank.")
        }
        return text
    }

    private static String normalizeOptionalFilePath(Project project, Object rawPath, String label) {
        if (rawPath == null) {
            return null
        }
        if (rawPath instanceof File) {
            return (rawPath as File).absolutePath
        }
        def text = rawPath.toString().trim()
        if (text.isEmpty()) {
            return null
        }
        try {
            return project.file(text).absolutePath
        } catch (Exception ex) {
            throw new GradleException("Invalid ${label} path '${text}': ${ex.message}", ex)
        }
    }

    private static String deriveRepoName(String repoUri) {
        def trimmed = repoUri.trim()
        def last = trimmed.tokenize('/').last()
        def withoutGit = last.endsWith('.git') ? last[0..-5] : last
        return withoutGit
    }

    private static Map<String, String> resolveDefaultRepoRef(Project project) {
        def override = (project.findProperty('lineageRepoRef')
                ?: project.providers.environmentVariable('LINEAGE_REPO_REF').orNull
                ?: project.findProperty('lineageSampleRef')
                ?: project.providers.environmentVariable('LINEAGE_SAMPLE_REF').orNull)
                ?.toString()?.trim()
        if (override) {
            return [value: override, source: "lineageRepoRef/LINEAGE_REPO_REF override"]
        }
        def branch = detectCurrentBranch(project)
        if (branch) {
            return [value: branch, source: "current git branch"]
        }
        return [value: "main", source: "fallback"]
    }

    private static String detectCurrentBranch(Project project) {
        try {
            def command = project.providers.exec {
                commandLine('git', 'rev-parse', '--abbrev-ref', 'HEAD')
                workingDir(project.rootProject.projectDir)
                ignoreExitValue = true
            }
            if (command.result.get().exitValue != 0) return null
            def output = command.standardOutput.asText.getOrElse('').trim()
            return output && output != 'HEAD' ? output : null
        } catch (Exception ignored) {
            return null
        }
    }

    private static List<String> deriveSchemaNames(File sourceDirectory) {
        if (sourceDirectory == null || !sourceDirectory.exists() || !sourceDirectory.isDirectory()) {
            return []
        }
        def childFolders = sourceDirectory.listFiles()?.findAll { it.isDirectory() }?.collect { it.name } ?: []
        return normalizeSchemaNames(childFolders, false).sort()
    }

    private static List<String> normalizeSchemaNames(List<?> values, boolean keepEmpty) {
        def out = []
        (values ?: []).each { raw ->
            if (raw == null) {
                return
            }
            def normalized = raw.toString().trim().toLowerCase(Locale.ROOT)
            if (normalized.isEmpty() && !keepEmpty) {
                return
            }
            out << normalized
        }
        return out.unique()
    }

    private static List<String> canonicalSchemaNames(List<?> values, Map<String, String> aliases, boolean keepEmpty) {
        normalizeSchemaNames(values, keepEmpty).collect { aliases.getOrDefault(it, it) }.unique()
    }

    private static Map<String, String> normalizeSchemaAliases(Map<?, ?> values) {
        def aliases = [:] as Map<String, String>
        (values ?: [:]).each { rawName, rawDomain ->
            def name = rawName == null ? '' : rawName.toString().trim().toLowerCase(Locale.ROOT)
            def domain = rawDomain == null ? '' : rawDomain.toString().trim().toLowerCase(Locale.ROOT)
            if (!name || !domain || name.contains('.') || domain.contains('.') || name.contains('|') || domain.contains('|')) {
                throw new GradleException("schemaAliases must map non-empty schema identifiers without dots or pipes.")
            }
            if (aliases.containsKey(name) && aliases[name] != domain) {
                throw new GradleException("Conflicting schemaAliases for '${name}'.")
            }
            aliases[name] = domain
        }
        aliases.each { name, domain ->
            if (aliases.containsKey(domain) && aliases[domain] != domain) {
                throw new GradleException("schemaAliases target '${domain}' must be a canonical domain, not another alias.")
            }
        }
        aliases
    }
}
