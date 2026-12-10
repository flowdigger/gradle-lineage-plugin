package org.flowdigger.gradle.lineage

import org.gradle.api.GradleException

class LineageProfiles {
    static final List<String> BUILT_IN_STRATEGIES = ['java', 'plsql', 'tsql', 'config']
    final Map<String, LineageProfile> items = [:]

    LineageProfiles() {
        BUILT_IN_STRATEGIES.each { name ->
            def profile = new LineageProfile(name)
            profile.strategy.set(name)
            items[name] = profile
        }
    }

    void profile(String name, Closure<?> closure) {
        def normalized = name?.trim()
        if (!normalized) {
            throw new GradleException('Lineage profile name must be non-empty.')
        }
        def profile = items.computeIfAbsent(normalized) { new LineageProfile(it) }
        configure(profile, closure)
    }

    static void configure(Object target, Closure<?> closure) {
        def configured = closure.rehydrate(target, closure.owner, closure.thisObject)
        configured.resolveStrategy = Closure.DELEGATE_FIRST
        configured.call()
    }
}

class LineageProfile {
    final String name
    final MutableProperty<String> strategy = new MutableProperty<>()
    final MutableListProperty<Object> catalogs = new MutableListProperty<>()
    final LineageStages stages = new LineageStages(LineageStages.SOURCE_STAGES)

    LineageProfile(String name) {
        this.name = name
    }

    void stages(Closure<?> closure) {
        LineageProfiles.configure(stages, closure)
    }
}

class LineageStages {
    static final List<String> SOURCE_STAGES = [
            'parseLineageSources', 'extractLineageObservations', 'deriveDirectFlows',
            'validateDirectFlows', 'mergeDirectFlows'
    ]
    static final List<String> UNIFORM_STAGES = [
            'extractLineageObservations', 'validateDirectFlows', 'mergeDirectFlows',
            'stitchLineage', 'validateLineage', 'exportGraphML', 'exportRDF',
            'exportLineageArtifacts', 'publishLineage'
    ]

    final List<String> allowed
    final Map<String, LineageStage> items = [:]

    LineageStages(List<String> allowed) {
        this.allowed = allowed.asImmutable()
    }

    void stage(String name, Closure<?> closure) {
        if (!(name in allowed)) {
            throw new GradleException("Unknown lineage stage '${name}'. Available: ${allowed.join(', ')}")
        }
        def stage = items.computeIfAbsent(name) { new LineageStage(it) }
        LineageProfiles.configure(stage, closure)
    }
}

class LineageStage {
    final String name
    final Map<String, Object> assets = [:]
    final Map<String, Object> parameters = [:]
    final Map<String, Object> taskProperties = [:]
    final List<Object> dependencies = []
    final MutableProperty<Object> outputFile = new MutableProperty<>()
    final MutableProperty<Object> outputDirectory = new MutableProperty<>()
    final MutableProperty<String> transform = new MutableProperty<>()
    Object replacementTask

    LineageStage(String name) {
        this.name = name
    }

    void stylesheet(String key, Object value) {
        asset(key, value)
    }

    void schema(String key, Object value) {
        asset(key, value)
    }

    void query(String key, Object value) {
        asset(key, value)
    }

    void asset(String key, Object value) {
        if (!key?.trim() || value == null) {
            throw new GradleException("Stage '${name}' asset key and value must be provided.")
        }
        assets[key.trim()] = value
    }

    void parameter(String key, Object value) {
        if (!key?.trim() || value == null) {
            throw new GradleException("Stage '${name}' parameter key and value must be provided.")
        }
        parameters[key.trim()] = value
    }

    void dependsOn(Object... tasks) {
        dependencies.addAll(tasks.flatten())
    }

    void taskProperty(String key, Object value) {
        if (!key?.trim() || value == null) {
            throw new GradleException("Stage '${name}' task property key and value must be provided.")
        }
        taskProperties[key.trim()] = value
    }

    Map<String, Object> effectiveTaskProperties() {
        def result = new LinkedHashMap<String, Object>(taskProperties)
        if (name == 'parseLineageSources' && parameters.containsKey('outputFormat')) {
            if (result.containsKey('outputFormat')) {
                throw new GradleException("Stage '${name}' cannot set outputFormat through both parameter and taskProperty in the same scope.")
            }
            result.outputFormat = parameters.outputFormat
        }
        result
    }

    void replaceWith(Object task) {
        if (task == null) {
            throw new GradleException("Stage '${name}' replacement task must be provided.")
        }
        replacementTask = task
    }

    static LineageStage combine(String name, LineageStage profile, LineageStage sourceSet) {
        def result = new LineageStage(name)
        [profile, sourceSet].findAll { it != null }.each { stage ->
            result.assets.putAll(stage.assets)
            result.parameters.putAll(stage.parameters)
            def properties = stage.effectiveTaskProperties()
            if (properties.containsKey('outputFormat')) {
                result.taskProperties.keySet().removeAll { it.endsWith('::outputFormat') }
            }
            result.taskProperties.putAll(properties)
            result.dependencies.addAll(stage.dependencies)
            if (stage.replacementTask != null) {
                result.replacementTask = stage.replacementTask
            }
            if (stage.outputFile.get() != null) {
                result.outputFile.set(stage.outputFile.get())
            }
            if (stage.outputDirectory.get() != null) {
                result.outputDirectory.set(stage.outputDirectory.get())
            }
            if (stage.transform.get() != null) {
                result.transform.set(stage.transform.get())
            }
        }
        if (name == 'parseLineageSources') result.parameters.remove('outputFormat')
        result
    }
}

class LineageArchitecture {
    final MutableProperty<String> inputFormat = new MutableProperty<>('model')
    final MutableProperty<Object> stylesheet = new MutableProperty<>()
    final List<Object> dependencies = []

    void dependsOn(Object... tasks) {
        dependencies.addAll(tasks.flatten())
    }
}
