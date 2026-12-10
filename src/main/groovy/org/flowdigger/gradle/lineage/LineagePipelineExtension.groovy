package org.flowdigger.gradle.lineage

class LineagePipelineExtension {
    /** Stable system identity used in typed stitching refs (urn:fd:<kind>:<systemId>:...). */
    String systemId
    /** Budget for the entry reachability closure in 5.merge; exhausting it fails the build. */
    Integer reachabilityMaxRounds = 1000
    String sourceRoot
    String buildRoot
    Boolean skipLineageValidations
    Boolean verifyVreJavaLineageCoverage = false
    List<String> schemaNames = []
    Map<String, String> schemaAliases = [:]
    String architectureModelFile
    String architectureProcessedFile
    String appSticherStylesheet
    LineageDefaults defaults

    final ReposConfig repos = new ReposConfig()
    final LineageProfiles profiles = new LineageProfiles()
    final LineageStages stages = new LineageStages(LineageStages.UNIFORM_STAGES)
    final LineageArchitecture architecture = new LineageArchitecture()

    void setAppSticherStylesheet(Object value) {
        this.@appSticherStylesheet = resolvePathValue(value)
    }

    void setArchitectureModelFile(Object value) {
        this.@architectureModelFile = resolvePathValue(value)
    }

    void setArchitectureProcessedFile(Object value) {
        this.@architectureProcessedFile = resolvePathValue(value)
    }

    private static String resolvePathValue(Object value) {
        def v = value
        if (v instanceof org.gradle.api.provider.Provider) {
            v = v.getOrNull()
        }
        if (v instanceof org.gradle.api.file.FileSystemLocation) {
            v = v.asFile
        }
        if (v instanceof File) {
            return v.absolutePath
        }
        v?.toString()
    }

    void repos(Closure<?> closure) {
        LineageProfiles.configure(repos, closure)
    }

    void profiles(Closure<?> closure) {
        LineageProfiles.configure(profiles, closure)
    }

    void defaults(Closure<?> closure) {
        LineageProfiles.configure(defaults, closure)
    }

    void stages(Closure<?> closure) {
        LineageProfiles.configure(stages, closure)
    }

    void architecture(Closure<?> closure) {
        LineageProfiles.configure(architecture, closure)
    }

}

class ReposConfig {
    final List<RepoConfig> items = []

    void repo(Closure<?> closure) {
        def repo = new RepoConfig()
        closure.delegate = repo
        closure.resolveStrategy = Closure.DELEGATE_FIRST
        closure.call()
        items << repo
    }
}

class RepoConfig {
    final MutableProperty<String> uri = new MutableProperty<>()
    final MutableProperty<String> ref = new MutableProperty<>()
    final List<SourceSetConfig> sourceSets = []

    void sourceSet(String name, Closure<?> closure) {
        def sourceSet = new SourceSetConfig(name)
        closure.delegate = sourceSet
        closure.resolveStrategy = Closure.DELEGATE_FIRST
        closure.call()
        sourceSets << sourceSet
    }
}

class SourceSetConfig {
    final String name
    final MutableProperty<String> parserPlugin = new MutableProperty<>()
    final MutableProperty<String> profile = new MutableProperty<>()
    final MutableProperty<Object> sourceDirectory = new MutableProperty<>()
    final MutableListProperty<String> includes = new MutableListProperty<>()
    final MutableListProperty<String> schemas = new MutableListProperty<>()
    final MutableProperty<String> component = new MutableProperty<>()
    final MutableProperty<Map<String, String>> packageComponents = new MutableProperty<>([:])
    final LineageStages stages = new LineageStages(LineageStages.SOURCE_STAGES)

    SourceSetConfig(String name) {
        this.name = name
    }

    void stages(Closure<?> closure) {
        LineageProfiles.configure(stages, closure)
    }
}

class MutableProperty<T> {
    private T value

    MutableProperty() {}

    MutableProperty(T defaultValue) {
        this.value = defaultValue
    }

    void set(T value) {
        this.value = value
    }

    T get() {
        return value
    }
}

class MutableListProperty<T> {
    private List<T> value = []

    void set(List<?> value) {
        this.value = (value ?: []).collect { it as T }
    }

    void set(T... values) {
        this.value = values ? values.toList() : []
    }

    void from(Object... values) {
        this.value = this.value + (values ? values.toList().flatten().collect { it as T } : [])
    }

    List<T> get() {
        return value
    }
}
