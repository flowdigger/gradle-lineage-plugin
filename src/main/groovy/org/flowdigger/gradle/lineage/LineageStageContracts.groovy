package org.flowdigger.gradle.lineage

import org.gradle.api.GradleException

class LineageStageContracts {
    private static final Map<String, List<String>> COMMON_SOURCE_ASSETS = [
            parseLineageSources       : [],
            validateDirectFlows       : ['collect', 'seed', 'schema'],
            mergeDirectFlows          : ['collect', 'seed', 'merge']
    ]
    private static final Map<String, List<String>> UNIFORM_ASSETS = [
            extractLineageObservations: ['implicitConfiguration', 'docTables'],
            validateDirectFlows       : ['collect', 'seed', 'schema'],
            mergeDirectFlows          : ['collect', 'seed', 'merge'],
            stitchLineage             : ['generateApps', 'postProcessApps', 'stitchLineage'],
            validateLineage           : ['schema'],
            exportGraphML             : ['stylesheet'],
            exportRDF                 : ['stylesheet'],
            exportLineageArtifacts    : ['json', 'appGraphML', 'appRDF', 'layoutScript', 'appJsonScript', 'requirements'],
            publishLineage            : []
    ]
    private static final Map<String, List<String>> SOURCE_TARGETS = [
            extractLineageObservations: ['normalizeDomain', 'filterDefinitions'],
            deriveDirectFlows         : ['mergeJava'],
            validateDirectFlows        : ['collect'],
            mergeDirectFlows          : ['collect']
    ]
    private static final Map<String, List<String>> UNIFORM_TARGETS = [
            stitchLineage         : ['generateApps', 'postProcessApps'],
            exportLineageArtifacts: ['json', 'appGraphML', 'appRDF', 'layout', 'appJson']
    ]
    private static final List<String> AGGREGATE_STAGES = [
            'extractLineageObservations', 'validateDirectFlows', 'mergeDirectFlows'
    ]

    static void validateSource(String strategy, String sourceName, Map<String, LineageStage> stages) {
        stages.each { name, stage ->
            if (strategy == 'config' && name in ['deriveDirectFlows', 'validateDirectFlows', 'mergeDirectFlows']) {
                if (configured(stage)) {
                    throw new GradleException("Configuration sourceSet '${sourceName}' does not run stage '${name}'.")
                }
                return
            }
            def allowed = new ArrayList<String>(COMMON_SOURCE_ASSETS[name] ?: [])
            if (name == 'extractLineageObservations') {
                if (strategy in ['java', 'plsql', 'tsql']) allowed << 'observe'
                if (strategy in ['plsql', 'tsql']) allowed << 'normalizeDomain'
                if (strategy == 'config') allowed << 'configuration'
            }
            if (name == 'deriveDirectFlows') {
                if (strategy in ['java', 'plsql', 'tsql']) allowed << 'directFlow'
                if (strategy == 'java') allowed.addAll(['mergeJava', 'seed'])
            }
            if (name == 'mergeDirectFlows' && strategy in ['plsql', 'tsql']) {
                allowed.addAll(['tableIndex', 'procedureIndex', 'callTree', 'tableSeed',
                                'procedureSeed', 'callTreeSeed', 'indexCoordinator'])
            }
            validateAssets(stage, allowed, "sourceSet '${sourceName}'")
            def targets = new ArrayList<String>(SOURCE_TARGETS[name] ?: [])
            if (!(strategy in ['plsql', 'tsql'])) targets.removeAll(['normalizeDomain', 'filterDefinitions'])
            if (strategy != 'java') targets.remove('mergeJava')
            validateParameterTargets(stage, targets, "sourceSet '${sourceName}'")
            validateTaskProperties(stage, targets, "sourceSet '${sourceName}'")
            if (!(name in ['parseLineageSources', 'extractLineageObservations']) && !stage.taskProperties.isEmpty()) {
                throw new GradleException("Stage '${name}' on '${sourceName}' does not produce configurable XIR.")
            }
            if (strategy in ['config', 'custom'] && !stage.taskProperties.isEmpty()) {
                throw new GradleException("Stage '${name}' on '${sourceName}' does not support taskProperty for strategy '${strategy}'.")
            }
            if (name == 'parseLineageSources') {
                def reserved = stage.parameters.keySet().intersect(['sourceDirectory', 'destinationDirectory', 'destinationDir'])
                if (!reserved.isEmpty()) {
                    throw new GradleException("Stage '${name}' on sourceSet '${sourceName}' cannot override ${reserved.join(', ')} as parameters; use sourceDirectory or outputDirectory instead.")
                }
            }
            if (stage.transform.get() != null && !(strategy == 'config' && name == 'extractLineageObservations')) {
                throw new GradleException("Stage '${name}' on sourceSet '${sourceName}' does not support transform.")
            }
            if (stage.replacementTask != null) {
                def usedAssets = stage.assets.keySet() as Set
                def remainingAssets = strategy in ['plsql', 'tsql'] && name == 'extractLineageObservations' ?
                        usedAssets - ['normalizeDomain'] : usedAssets
                def remainingParameters = stage.parameters.keySet().findAll {
                    !(strategy in ['plsql', 'tsql'] && name == 'extractLineageObservations' &&
                            (it.startsWith('normalizeDomain::') || it.startsWith('filterDefinitions::')))
                }
                def remainingProperties = stage.taskProperties.keySet().findAll {
                    !(strategy in ['plsql', 'tsql'] && name == 'extractLineageObservations' &&
                            (it.startsWith('normalizeDomain::') || it.startsWith('filterDefinitions::')))
                }
                if (!remainingAssets.isEmpty() || !remainingParameters.isEmpty() || !remainingProperties.isEmpty() || stage.transform.get() != null) {
                    throw new GradleException("Stage '${name}' on sourceSet '${sourceName}' cannot combine replacement with unused assets, parameters, or transform.")
                }
            }
        }
    }

    static void validateUniform(Map<String, LineageStage> stages) {
        stages.each { name, stage ->
            validateAssets(stage, UNIFORM_ASSETS[name] ?: [], 'uniform pipeline')
            validateParameterTargets(stage, UNIFORM_TARGETS[name] ?: [], 'uniform pipeline')
            validateTaskProperties(stage, name == 'stitchLineage' ? ['postProcessApps'] : [], 'uniform pipeline')
            if (name != 'stitchLineage' && !stage.taskProperties.isEmpty()) {
                throw new GradleException("Uniform stage '${name}' does not support taskProperty.")
            }
            if (name == 'stitchLineage' && stage.taskProperties.containsKey('outputFormat')) {
                throw new GradleException("Uniform stage '${name}' requires taskProperty 'postProcessApps::outputFormat'.")
            }
            if (stage.transform.get() != null) {
                throw new GradleException("Uniform stage '${name}' does not support transform.")
            }
            if (name in AGGREGATE_STAGES &&
                    (stage.replacementTask != null || !stage.dependencies.isEmpty() || !stage.parameters.isEmpty() ||
                            stage.outputFile.get() != null || stage.outputDirectory.get() != null)) {
                throw new GradleException("Uniform aggregate '${name}' supports asset overrides only; configure tasks and outputs on source-set stages.")
            }
            if (stage.replacementTask != null && (!stage.assets.isEmpty() || !stage.parameters.isEmpty() || !stage.taskProperties.isEmpty())) {
                throw new GradleException("Uniform stage '${name}' cannot combine replacement with unused assets or parameters.")
            }
        }
    }

    static String outputFormat(Object value, String scope) {
        def resolved = value instanceof org.gradle.api.provider.Provider ? value.getOrNull() : value
        def format = resolved?.toString()?.trim()?.toLowerCase(Locale.ROOT)
        if (!(format in ['compact', 'beautified'])) {
            throw new GradleException("${scope} must be 'compact' or 'beautified', got: ${resolved}")
        }
        format
    }

    private static void validateTaskProperties(LineageStage stage, List<String> targets, String scope) {
        stage.effectiveTaskProperties().each { key, value ->
            def pieces = key.split('::', -1)
            if (!(pieces.size() == 1 && key == 'outputFormat') &&
                    !(pieces.size() == 2 && pieces[0] in targets && pieces[1] == 'outputFormat')) {
                throw new GradleException("Unknown task property '${key}' for stage '${stage.name}' in ${scope}.")
            }
            outputFormat(value, "Task property '${key}' in ${scope}")
        }
    }

    private static void validateAssets(LineageStage stage, List<String> allowed, String scope) {
        def unknown = stage.assets.keySet() - allowed
        if (!unknown.isEmpty()) {
            throw new GradleException("Unknown asset(s) ${unknown.join(', ')} for stage '${stage.name}' in ${scope}. Available: ${allowed.join(', ') ?: '(none)'}")
        }
    }

    private static void validateParameterTargets(LineageStage stage, List<String> targets, String scope) {
        stage.parameters.keySet().findAll { it.contains('::') }.each { key ->
            def pieces = key.split('::', -1)
            if (pieces.size() != 2 || !(pieces[0] in targets) || !pieces[1]) {
                throw new GradleException("Unknown parameter target '${key}' for stage '${stage.name}' in ${scope}. Available targets: ${targets.join(', ') ?: '(none)'}")
            }
        }
    }

    private static boolean configured(LineageStage stage) {
        stage.replacementTask != null || !stage.assets.isEmpty() || !stage.parameters.isEmpty() || !stage.taskProperties.isEmpty() ||
                !stage.dependencies.isEmpty() || stage.outputFile.get() != null ||
                stage.outputDirectory.get() != null || stage.transform.get() != null
    }
}
