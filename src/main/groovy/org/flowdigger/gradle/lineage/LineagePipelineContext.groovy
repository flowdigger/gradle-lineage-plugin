package org.flowdigger.gradle.lineage

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.UnknownTaskException
import org.gradle.api.file.FileSystemLocation
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider

class LineagePipelineContext {
    Project project
    Map<String, Object> cfg
    LineagePipelineExtension ext

    Class<?> xmlAstPlsqlTaskClass
    Class<?> xmlAstTsqlTaskClass
    Class<?> xmlAstJavaTaskClass
    Class<?> xsltTaskClass
    Class<?> xqueryTaskClass
    Class<?> schematronTaskClass
    Class<?> ooxmlTaskClass
    Class<?> pythonRunnerTaskClass
    Class<?> copyTaskClass

    String buildRoot
    String parseRoot
    String observeRoot
    String directFlowRoot
    String validateDirectFlowRoot
    String mergeRoot
    String stitchRoot
    String validateRoot
    String exportRoot
    String publishRoot
    String sqlIndexRoot
    LineageAssets assets
    Map<String, Object> uniformOutputs = [:]

    List<Map<String, Object>> sqlSourceSets
    List<Map<String, Object>> javaSourceSets
    List<String> javaSourceSetNames
    Map<String, String> javaTaskSuffixes
    List<String> schemaNames
    String sqlPrimarySourceSet
    boolean cleanRequested

    Closure<String> toTaskSuffix
    Closure<Boolean> parseBool
    Closure<String> toCollectionUri

    /** Absolute path of default pipeline asset, e.g. asset('6.stitch/xsl/call-app.xsl'). */
    String asset(String logicalPath) {
        assets.path(logicalPath)
    }

    LineageStage sourceStage(Map sourceSet, String stageName) {
        sourceSet.stages[stageName] as LineageStage
    }

    Object sourceAsset(Map sourceSet, String stageName, String key, String defaultPath) {
        def overrides = sourceStage(sourceSet, stageName).assets
        overrides.containsKey(key) ? overrides[key] : asset(defaultPath)
    }

    Object uniformAsset(String stageName, String key, String defaultPath) {
        def stage = cfg.uniformStages[stageName] as LineageStage
        stage?.assets?.containsKey(key) ? stage.assets[key] : asset(defaultPath)
    }

    Provider<File> fileProvider(Object value) {
        def baseDir = project.projectDir
        def asFile = { Object resolved ->
            if (resolved instanceof FileSystemLocation) return resolved.asFile
            def file = resolved instanceof File ? resolved : new File(resolved.toString())
            file.absolute ? file : new File(baseDir, file.path)
        }
        value instanceof Provider ? value.map(asFile) : project.provider { asFile(value) }
    }

    void setFileProperty(Object task, String property, Object value) {
        def fileProperty = task."${property}"
        if (value instanceof Provider) {
            fileProperty.fileProvider(fileProvider(value))
        } else {
            fileProperty.set(fileProvider(value).get())
        }
        if (property == 'inputFile') {
            task.source(fileProvider(value))
        } else if (property == 'outputFile') {
            def destination = fileProvider(value)
            task.doFirst {
                def output = destination.get()
                if (task instanceof org.gradle.api.tasks.SourceTask &&
                        task.source.files.any { it.canonicalFile == output.canonicalFile }) {
                    throw new GradleException("Task '${task.path}' cannot overwrite its input file ${output}.")
                }
                if (output.exists() && !output.delete()) {
                    throw new GradleException("Cannot replace output file ${output} for task '${task.path}'.")
                }
            }
        } else if (property == 'outputDir' &&
                ((xsltTaskClass != null && xsltTaskClass.isInstance(task)) ||
                        (xqueryTaskClass != null && xqueryTaskClass.isInstance(task)))) {
            def destination = fileProvider(value)
            task.doFirst {
                def outputRoot = destination.get().canonicalFile
                def extension = task.outputExtension.get().toString()
                task.source.visit { details ->
                    if (!details.directory) {
                        def relative = details.relativePath.pathString
                        def dot = relative.lastIndexOf('.')
                        def output = new File(outputRoot, (dot >= 0 ? relative.substring(0, dot) : relative) + extension).canonicalFile
                        if (!output.toPath().startsWith(outputRoot.toPath()) || output == details.file.canonicalFile) {
                            throw new GradleException("Invalid output path ${output} for task '${task.path}'.")
                        }
                        if (output.exists() && !output.delete()) {
                            throw new GradleException("Cannot replace output file ${output} for task '${task.path}'.")
                        }
                    }
                }
            }
        }
    }

    void trackCollectionInput(Task task, Object directory, String pattern) {
        task.inputs.files(project.files(fileProvider(directory)).asFileTree.matching { include pattern })
    }

    void configureParserOutputCleanup(Object producer, Object inputs, Object outputDirectory, Object extension) {
        def parserInputs = project.files(inputs).asFileTree
        def parserOutput = fileProvider(outputDirectory)
        producer.configure { parser ->
            parser.doFirst { current ->
                ManagedLineageOutputsTask.clearParserOutputs(parserInputs, parserOutput.get(),
                        extension instanceof Provider ? extension.get().toString() : extension.toString(), current.force.get())
            }
        }
    }

    Object manageBatchOutputs(Object producer, Object inputs, Object outputDirectory, Object outputExtension,
                              Object... upstream) {
        def producerName = producer.name.toString()
        def suffix = toTaskSuffix(producerName)
        def manifest = project.file("${parseRoot}/.lineage-managed/${producerName}.json")
        def root = fileProvider(outputDirectory)
        def managedInputs = project.files(inputs).asFileTree
        def extension = outputExtension instanceof Provider ? outputExtension.map { it.toString() } :
                project.provider { outputExtension.toString() }
        def configure = { ManagedLineageOutputsTask task, boolean record ->
            task.group = 'lineage'
            task.inputFiles.from(inputs)
            task.managedDirectory.fileProvider(root)
            task.manifestFile.set(manifest)
            task.outputExtension.set(outputExtension)
            task.record.set(record)
        }
        def prune = project.tasks.register("pruneManaged${suffix}", ManagedLineageOutputsTask) { task ->
            configure(task, false)
            task.dependsOn(upstream.flatten())
            task.outputs.dir(root)
            task.outputs.upToDateWhen { false }
        }
        def record = project.tasks.register("recordManaged${suffix}", ManagedLineageOutputsTask) { task ->
            configure(task, true)
            task.dependsOn(producer)
        }
        producer.configure { task ->
            task.dependsOn(prune)
            task.doLast {
                ManagedLineageOutputsTask.recordOutputs(managedInputs, root.get(), manifest, extension.get())
            }
        }
        record
    }

    Object stageParameter(Map sourceSet, String stageName, String name, Object fallback) {
        def parameters = sourceStage(sourceSet, stageName).parameters
        parameters.containsKey(name) ? parameters[name] : fallback
    }

    Object sourceOutputDirectory(Map sourceSet, String stageName, Object defaultValue) {
        def stage = sourceStage(sourceSet, stageName)
        if (stage.outputFile.get() != null) {
            throw new GradleException("Stage '${stageName}' for sourceSet '${sourceSet.name}' requires outputDirectory, not outputFile.")
        }
        def value = stage.outputDirectory.get()
        if (stage.replacementTask != null && value == null) {
            throw new GradleException("Replacement for '${stageName}' on sourceSet '${sourceSet.name}' must declare outputDirectory.")
        }
        value ?: defaultValue
    }

    Provider<String> collectionUri(Object directory, String selectPattern) {
        fileProvider(directory).map { File dir ->
            def uri = dir.toURI().toString()
            "${uri.endsWith('/') ? uri : uri + '/'}?select=${selectPattern};recurse=yes;on-error=ignore".toString()
        }
    }

    void configureSourceTask(Task task, Map sourceSet, String stageName, Object... upstream) {
        configureStageTask(task, sourceStage(sourceSet, stageName), null, true, upstream)
    }

    void configureSourceSubtask(Task task, Map sourceSet, String stageName, String target, Object... upstream) {
        configureStageTask(task, sourceStage(sourceSet, stageName), target, false, upstream)
    }

    void configureUniformTask(Task task, String stageName, Object... upstream) {
        configureStageTask(task, cfg.uniformStages[stageName] as LineageStage, null, true, upstream)
    }

    void configureUniformSubtask(Task task, String stageName, String target, Object... upstream) {
        configureStageTask(task, cfg.uniformStages[stageName] as LineageStage, target, false, upstream)
    }

    void configureXirOutput(Task task, LineageStage stage, String target, boolean safe, String reason) {
        def properties = stage?.effectiveTaskProperties() ?: [:]
        def value = properties.containsKey("${target}::outputFormat".toString()) ?
                properties["${target}::outputFormat".toString()] : properties.outputFormat
        def requested = value instanceof Provider ? value.map {
            LineageStageContracts.outputFormat(it, 'XIR outputFormat')
        } : value != null ? project.providers.provider {
            LineageStageContracts.outputFormat(value, 'XIR outputFormat')
        } : ext.defaults.xirOutputFormat.map {
            LineageStageContracts.outputFormat(it, 'defaults.xirOutputFormat')
        }
        if (!task.hasProperty('outputFormat')) {
            if (requested.present) {
                throw new GradleException("Task '${task.path}' requires a companion plugin with XIR outputFormat support (1.1.2).")
            }
            return
        }
        def extension = task.hasProperty('targetExtension') ? task.targetExtension : task.outputExtension
        def existing = task.outputFormat.getOrElse('compact').toString()
        def explicitFormat = value != null
        def effective = extension.map { suffix ->
            if (!suffix.toString().equalsIgnoreCase('.xir')) {
                return explicitFormat ? requested.getOrElse(existing) : existing
            }
            if (!requested.present) return existing
            safe ? requested.getOrElse(existing) : 'compact'
        }
        task.outputFormat.convention(effective)
        if (task.hasProperty('xirStructuralIndentation')) {
            task.xirStructuralIndentation.convention(requested.map { safe }.orElse(false))
        }
        if (!safe) {
            task.doFirst { current ->
                if (extension.get().toString().equalsIgnoreCase('.xir') &&
                        requested.orNull == 'beautified') {
                    current.logger.warn("{}: using compact XIR; {}.", current.path, reason)
                }
            }
        }
    }

    boolean builtInSourceTransforms(Map sourceSet) {
        !sourceSet.stages.values().any { stage ->
            stage.replacementTask != null || !stage.assets.isEmpty() || stage.transform.get() != null
        }
    }

    private void configureStageTask(Task task, LineageStage stage, String target, boolean primary, Object... upstream) {
        task.dependsOn(upstream.flatten())
        if (stage == null) return
        task.dependsOn(stage.dependencies)
        stage.parameters.each { key, value ->
            def qualified = key.contains('::')
            def parts = qualified ? key.split('::', 2) : [null, key]
            if (qualified ? parts[0] != target : !primary) return
            def parameterName = parts[1]
            if (task.metaClass.respondsTo(task, 'param', String, Object)) {
                if (value instanceof Provider) {
                    task.params.put(parameterName, value.map { it.toString() })
                } else {
                    task.param(parameterName, value)
                }
            } else {
                def property = task.metaClass.hasProperty(task, parameterName)
                if (property == null) {
                    throw new GradleException("Unknown parameter '${key}' for stage '${stage.name}' task '${task.path}'.")
                }
                def propertyValue = task."${parameterName}"
                if (propertyValue != null && propertyValue.metaClass.respondsTo(propertyValue, 'set', Object)) {
                    propertyValue.set(value)
                } else {
                    task."${parameterName}" = value
                }
            }
        }
    }

    Object uniformOutput(String stageName, boolean directory, Object defaultValue) {
        def stage = cfg.uniformStages[stageName] as LineageStage
        if (stage == null) return defaultValue
        def wrong = directory ? stage.outputFile.get() : stage.outputDirectory.get()
        def expectedName = directory ? 'outputDirectory' : 'outputFile'
        if (wrong != null) {
            throw new GradleException("Uniform stage '${stageName}' requires ${expectedName}.")
        }
        def value = directory ? stage.outputDirectory.get() : stage.outputFile.get()
        if (stage.replacementTask != null && value == null) {
            throw new GradleException("Replacement for uniform stage '${stageName}' must declare ${expectedName}.")
        }
        value ?: defaultValue
    }

    Object uniformReplacement(String stageName, Object output, boolean directory, Object... upstream) {
        def stage = cfg.uniformStages[stageName] as LineageStage
        if (stage?.replacementTask == null) return null
        registerReplacement(stage, "uniform stage '${stageName}'", "verifyUniform${stageName.capitalize()}Output",
                output, directory, upstream)
    }

    Object sourceReplacement(Map sourceSet, String stageName, Object outputDirectory, Object... upstream) {
        def stage = sourceStage(sourceSet, stageName)
        if (stage.replacementTask == null) return null
        registerReplacement(stage, "'${stageName}' on sourceSet '${sourceSet.name}'",
                "verify${stageName.capitalize()}${toTaskSuffix(sourceSet.key.toString())}Output",
                outputDirectory, true, upstream)
    }

    private Object registerReplacement(LineageStage stage, String label, String verifierName, Object output,
                                       boolean directory, Object... upstream) {
        def replacement = stage.replacementTask
        def provider
        if (replacement instanceof TaskProvider) {
            provider = replacement
        } else if (replacement instanceof Task) {
            provider = replacement
        } else if (replacement instanceof CharSequence) {
            def taskName = replacement.toString()
            if (taskName.lastIndexOf(':') > 0) {
                provider = taskName
            } else {
                try {
                    provider = project.tasks.named(taskName.startsWith(':') ? taskName.substring(1) : taskName)
                } catch (UnknownTaskException ex) {
                    throw new GradleException("Replacement task '${taskName}' for ${label} was not found.", ex)
                }
            }
        } else {
            throw new GradleException("Replacement for ${label} must be a task name, path, Task, or TaskProvider.")
        }
        def configureReplacement = { Task task ->
            def references = (upstream.flatten() + stage.dependencies).collect { dependency ->
                dependency instanceof CharSequence && !dependency.toString().contains(':') ?
                        project.tasks.named(dependency.toString()) : dependency
            }
            task.dependsOn(references)
            if (directory) task.outputs.dir(fileProvider(output))
            else task.outputs.file(fileProvider(output))
        }
        if (provider instanceof CharSequence) {
            project.gradle.projectsEvaluated {
                try {
                    configureReplacement(project.tasks.getByPath(provider.toString()))
                } catch (UnknownTaskException ex) {
                    throw new GradleException("Replacement task '${provider}' for ${label} was not found.", ex)
                }
            }
        } else if (provider instanceof TaskProvider) {
            provider.configure(configureReplacement)
        } else {
            configureReplacement(provider as Task)
        }
        def expected = fileProvider(output)
        project.tasks.register(verifierName) {
            group = 'lineage'
            dependsOn(provider)
            doLast {
                def exists = directory ? expected.get().isDirectory() : expected.get().isFile()
                if (!exists) {
                    throw new GradleException("Replacement for ${label} did not produce ${directory ? 'directory' : 'file'} ${expected.get()}.")
                }
            }
        }
    }

    static LineagePipelineContext create(Project project, Map<String, Object> cfg, LineagePipelineExtension ext) {
        project.pluginManager.apply('org.flowdigger.xml')
        project.pluginManager.apply('org.flowdigger.ooxml')
        project.pluginManager.apply('org.flowdigger.python')
        if (cfg.plsqlEnabled) {
            project.pluginManager.apply('org.flowdigger.antlr.plsql')
        }
        if (cfg.tsqlEnabled) {
            project.pluginManager.apply('org.flowdigger.antlr.tsql')
        }
        if (cfg.javaEnabled) {
            project.pluginManager.apply('org.flowdigger.antlr.java')
        }

        def ctx = new LineagePipelineContext(project: project, cfg: cfg, ext: ext)
        ctx.xmlAstPlsqlTaskClass = cfg.plsqlEnabled ? resolveTaskClass(project, 'org.flowdigger.gradle.antlr.XmlAstPlsqlGradleTask') : null
        ctx.xmlAstTsqlTaskClass = cfg.tsqlEnabled ? resolveTaskClass(project, 'org.flowdigger.gradle.antlr.XmlAstTsqlGradleTask') : null
        ctx.xmlAstJavaTaskClass = cfg.javaEnabled ? resolveTaskClass(project, 'org.flowdigger.gradle.antlr.XmlAstJavaGradleTask') : null
        ctx.xsltTaskClass = resolveTaskClass(project, 'org.flowdigger.gradle.xml.XsltTask')
        ctx.xqueryTaskClass = cfg.configSourceSets.any {
            it.stages.extractLineageObservations.transform.get() == 'xquery'
        } ? resolveTaskClass(project, 'org.flowdigger.gradle.xml.XQueryTask') : null
        ctx.schematronTaskClass = resolveTaskClass(project, 'org.flowdigger.gradle.xml.SchematronTask')
        ctx.ooxmlTaskClass = resolveTaskClass(project, 'org.flowdigger.gradle.ooxml.OoXmlToCanonicalTask')
        ctx.pythonRunnerTaskClass = resolveTaskClass(project, 'org.flowdigger.gradle.python.PythonRunnerTask')
        ctx.copyTaskClass = resolveTaskClass(project, 'org.gradle.api.tasks.Copy')

        ctx.toTaskSuffix = { String key -> LineageTaskNames.toTaskSuffix(key) }
        ctx.parseBool = { Object v ->
            def s = (v ?: '').toString().trim().toLowerCase()
            s in ['1', 'true', 'yes', 'y', 'on']
        }
        ctx.cleanRequested = project.gradle.startParameter.taskNames.any { taskName ->
            taskName == 'clean' || taskName.endsWith(':clean') || taskName == 'cleanAllLineage' || taskName.endsWith(':cleanAllLineage')
        }
        ctx.assets = ext.defaults != null ? ext.defaults.assets : LineageAssets.create(project)
        project.logger.info("Lineage default assets: ${ctx.assets.origin}")
        ctx.toCollectionUri = { String dirPath, String selectPattern ->
            def dirUri = project.file(dirPath).toURI().toString()
            def normalized = dirUri.endsWith('/') ? dirUri : "${dirUri}/"
            "${normalized}?select=${selectPattern};recurse=yes;on-error=ignore"
        }

        ctx.buildRoot = cfg.buildRoot.toString()
        ctx.parseRoot = "${ctx.buildRoot}/1.parse"
        ctx.observeRoot = "${ctx.buildRoot}/2.observe"
        ctx.directFlowRoot = "${ctx.buildRoot}/3.direct-flow"
        ctx.validateDirectFlowRoot = "${ctx.buildRoot}/4.validate-direct-flow"
        ctx.mergeRoot = "${ctx.buildRoot}/5.merge"
        ctx.stitchRoot = "${ctx.buildRoot}/6.stitch"
        ctx.validateRoot = "${ctx.buildRoot}/7.validate-lineage"
        ctx.exportRoot = "${ctx.buildRoot}/8.export"
        ctx.publishRoot = "${ctx.buildRoot}/9.publish"
        ctx.sqlIndexRoot = "${ctx.mergeRoot}/sql-index"
        ctx.uniformOutputs.stitchLineage = ctx.uniformOutput('stitchLineage', false, "${ctx.stitchRoot}/stitched-lineage.xml")
        ctx.uniformOutputs.validateLineage = ctx.uniformOutput('validateLineage', true, ctx.validateRoot)
        ctx.uniformOutputs.exportLineageArtifacts = ctx.uniformOutput('exportLineageArtifacts', true, ctx.exportRoot)
        def exportDirectory = ctx.fileProvider(ctx.uniformOutputs.exportLineageArtifacts)
        ctx.uniformOutputs.exportGraphML = ctx.uniformOutput('exportGraphML', false,
                exportDirectory.map { new File(it, 'graphml/lineage.graphml') })
        ctx.uniformOutputs.exportRDF = ctx.uniformOutput('exportRDF', false,
                exportDirectory.map { new File(it, 'rdf/lineage.rdf') })
        ctx.uniformOutputs.publishLineage = ctx.uniformOutput('publishLineage', true, "${ctx.publishRoot}/artifacts")

        ctx.sqlSourceSets = (cfg.sqlSourceSets ?: []) as List<Map<String, Object>>
        ctx.javaSourceSets = (cfg.javaSourceSets ?: []) as List<Map<String, Object>>
        ctx.javaSourceSetNames = (cfg.javaSourceSetNames ?: []).collect { it.toString() }.sort()
        ctx.javaTaskSuffixes = ctx.javaSourceSetNames.collectEntries { [(it): ctx.toTaskSuffix(it)] } as Map<String, String>
        ctx.schemaNames = (cfg.schemaNames ?: []).collect { it.toString() }
        ctx.sqlPrimarySourceSet = ctx.sqlSourceSets ? ctx.sqlSourceSets[0].name.toString() : null

        return ctx
    }

    private static Class<?> resolveTaskClass(Project project, String className) {
        def candidates = [
                project.buildscript.classLoader,
                Thread.currentThread().contextClassLoader,
                LineagePipelineContext.classLoader
        ].findAll { it != null }

        for (def classLoader : candidates) {
            try {
                return classLoader.loadClass(className)
            } catch (ClassNotFoundException ignored) {
                // Try next candidate classloader.
            }
        }

        throw new GradleException("Required task class '${className}' not found in plugin/buildscript classpath.")
    }
}
