package org.flowdigger.gradle.lineage.pipeline.step1

import org.gradle.api.GradleException

class Step1ParseTasksRegistrar {
    static void register(def ctx) {
        def parseTasks = []
        def configureSqlTask = { Object t, Map<String, Object> sourceSet, Object outputDirectory ->
            t.compression = sourceSet.parserKind == 'plsql'
            t.sourceDirectory.set(ctx.project.file(sourceSet.sourceDirectoryAbsolute.toString()))
            ctx.setFileProperty(t, 'destinationDirectory', outputDirectory)
            t.includes.set(sourceSet.includes as List<String>)
            t.executionModel.set('VIRTUAL_THREADS')
            t.parallelism.set(3)
            t.aggressiveGc.set(true)
            t.gcEveryFiles.set(20)
            t.gcHeapThresholdPercent.set(80)
            t.targetExtension.set('.xir')
            t.continueOnError.set(true)
            t.failOnError.set(false)
            t.failOnTransformationError.set(false)
            t.force.set(false)
            t.suppressStackTrace.set(true)
        }
        ctx.cfg.sourceSets.each { sourceSet ->
            def key = sourceSet.key.toString()
            def taskSuffix = ctx.toTaskSuffix(key)
            def kind = sourceSet.parserKind.toString()
            def bucket = kind in ['plsql', 'tsql'] ? 'sql' : kind
            def outputDirectory = ctx.sourceOutputDirectory(sourceSet, 'parseLineageSources',
                    "${ctx.parseRoot}/${bucket}/${key}/${kind == 'config' ? 'files' : 'ast'}")
            sourceSet.stageOutputs = [parseLineageSources: outputDirectory]
            sourceSet.stageTasks = [:]
            def task = ctx.sourceReplacement(sourceSet, 'parseLineageSources', outputDirectory, 'syncLineageRepos')
            if (task == null && kind in ['plsql', 'tsql']) {
                def taskName = "parse${kind == 'plsql' ? 'Plsql' : 'Tsql'}Sources${taskSuffix}"
                def taskClass = kind == 'plsql' ? ctx.xmlAstPlsqlTaskClass : ctx.xmlAstTsqlTaskClass
                task = ctx.project.tasks.register(taskName, taskClass) { t ->
                    t.group = 'lineage'
                    t.description = "Phase 1.parse ${kind} AST extraction for ${key}."
                    configureSqlTask(t, sourceSet as Map<String, Object>, outputDirectory)
                    ctx.configureSourceTask(t, sourceSet, 'parseLineageSources', 'syncLineageRepos')
                    ctx.configureXirOutput(t, ctx.sourceStage(sourceSet, 'parseLineageSources'), null,
                            ctx.builtInSourceTransforms(sourceSet), 'custom source transforms have no proven whitespace policy')
                }
            } else if (task == null && kind == 'java') {
                task = ctx.project.tasks.register("parseJavaSources${taskSuffix}", ctx.xmlAstJavaTaskClass) { t ->
                    t.group = 'lineage'
                    t.description = "Phase 1.parse Java AST extraction for ${key}."
                    t.sourceDirectory.set(ctx.project.file(sourceSet.sourceDirectoryAbsolute.toString()))
                    ctx.setFileProperty(t, 'destinationDirectory', outputDirectory)
                    t.targetExtension.convention('.xir')
                    t.includes.set(sourceSet.includes as List<String>)
                    t.outputFormat.convention('beautified')
                    t.continueOnError.set(true)
                    t.force.set(false)
                    ctx.configureSourceTask(t, sourceSet, 'parseLineageSources', 'syncLineageRepos')
                    ctx.configureXirOutput(t, ctx.sourceStage(sourceSet, 'parseLineageSources'), null,
                            ctx.builtInSourceTransforms(sourceSet), 'custom source transforms have no proven whitespace policy')
                }
            } else if (task == null && kind == 'config') {
                task = ctx.project.tasks.register("parseConfigSources${taskSuffix}", ctx.copyTaskClass) { t ->
                    t.group = 'lineage'
                    t.description = "Stage configuration sources for ${key}."
                    t.from(sourceSet.sourceDirectoryAbsolute)
                    t.into(ctx.fileProvider(outputDirectory))
                    t.include(sourceSet.includes as List<String>)
                    ctx.configureSourceTask(t, sourceSet, 'parseLineageSources', 'syncLineageRepos')
                }
            } else if (task == null) {
                throw new GradleException("Custom profile '${sourceSet.profile}' must replace parseLineageSources for sourceSet '${sourceSet.name}'.")
            }
            if (ctx.sourceStage(sourceSet, 'parseLineageSources').replacementTask == null) {
                def includes = ctx.stageParameter(sourceSet, 'parseLineageSources', 'includes', sourceSet.includes)
                def excludes = ctx.stageParameter(sourceSet, 'parseLineageSources', 'excludes', [])
                if (includes instanceof org.gradle.api.provider.Provider) includes = includes.get()
                if (excludes instanceof org.gradle.api.provider.Provider) excludes = excludes.get()
                def inputFiles = ctx.project.fileTree(sourceSet.sourceDirectoryAbsolute.toString()) {
                    include(includes as List<String>)
                    exclude(excludes as List<String>)
                }
                def sourceName = sourceSet.name.toString()
                def extension = kind == 'config' ? ctx.project.provider { '' } : task.get().targetExtension.map { value ->
                    if (!(value == '.xir' || value.toString().endsWith('.xml'))) {
                        throw new GradleException("Stage 'parseLineageSources' on sourceSet '${sourceName}' requires targetExtension '.xir' or an extension ending in '.xml'.")
                    }
                    value.toString()
                }
                extension.get()
                if (kind == 'java') sourceSet.parseOutputExtension = extension
                if (kind in ['java', 'plsql', 'tsql']) {
                    def sourceDirectory = ctx.project.file(sourceSet.sourceDirectoryAbsolute.toString())
                    def manifest = ctx.project.file("${ctx.parseRoot}/.lineage-managed/${task.name}.json")
                    task.configure { parser ->
                        parser.onlyIf('source directory exists or has not been processed before') { current ->
                            if (!sourceDirectory.exists() && manifest.isFile()) {
                                current.logger.lifecycle("Lineage source directory ${sourceDirectory} was removed; skipping ${current.path}.")
                                return false
                            }
                            true
                        }
                    }
                    ctx.configureParserOutputCleanup(task, inputFiles, outputDirectory, extension)
                }
                task = ctx.manageBatchOutputs(task, inputFiles, outputDirectory, extension,
                        'syncLineageRepos', ctx.sourceStage(sourceSet, 'parseLineageSources').dependencies)
            }
            sourceSet.stageTasks.parseLineageSources = task
            parseTasks << task
        }

        ctx.project.tasks.register("parseLineageSources") {
            group = 'lineage'
            description = 'Lifecycle stage: parseLineageSources'
            dependsOn("syncLineageRepos")
            dependsOn(parseTasks)
        }
    }
}
