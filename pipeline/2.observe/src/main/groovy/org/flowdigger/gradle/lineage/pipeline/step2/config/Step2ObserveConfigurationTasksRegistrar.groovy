package org.flowdigger.gradle.lineage.pipeline.step2.config

import org.gradle.api.GradleException
import org.gradle.api.file.DuplicatesStrategy

class Step2ObserveConfigurationTasksRegistrar {
    static Object register(def ctx) {
        def taskName = 'generateConfiguration'
        if (ctx.cfg.configSourceSets) {
            def outputs = []
            def tasks = []
            ctx.cfg.configSourceSets.each { sourceSet ->
                def key = sourceSet.key.toString()
                def stage = ctx.sourceStage(sourceSet, 'extractLineageObservations')
                def outputDirectory = ctx.sourceOutputDirectory(sourceSet, 'extractLineageObservations',
                        "${ctx.observeRoot}/configuration-source/${key}")
                def parseTask = sourceSet.stageTasks.parseLineageSources
                def task = ctx.sourceReplacement(sourceSet, 'extractLineageObservations', outputDirectory, parseTask)
                if (task == null) {
                    def transform = stage.transform.get() ?: 'xslt'
                    if (!(transform in ['xslt', 'xquery'])) {
                        throw new GradleException("Unknown configuration transform '${transform}' for sourceSet '${sourceSet.name}'.")
                    }
                    if (transform == 'xquery' && !stage.assets.containsKey('configuration')) {
                        throw new GradleException("XQuery configuration sourceSet '${sourceSet.name}' must declare query 'configuration'.")
                    }
                    def taskClass = transform == 'xquery' ? ctx.xqueryTaskClass : ctx.xsltTaskClass
                    def inputs = ctx.project.files(ctx.fileProvider(sourceSet.stageOutputs.parseLineageSources)).asFileTree.matching {
                        include '**/*.xml'
                    }
                    task = ctx.project.tasks.register("observeConfig${ctx.toTaskSuffix(key)}", taskClass) { t ->
                        t.group = 'lineage'
                        t.description = "Transform configuration for ${key}."
                        if (transform == 'xquery') {
                            ctx.setFileProperty(t, 'queryFile', stage.assets.configuration)
                        } else {
                            ctx.setFileProperty(t, 'stylesheet', ctx.sourceAsset(sourceSet, 'extractLineageObservations',
                                    'configuration', '2.observe/xsl/config/configuration-prep.xsl'))
                        }
                        t.source(inputs)
                        ctx.setFileProperty(t, 'outputDir', outputDirectory)
                        ctx.configureSourceTask(t, sourceSet, 'extractLineageObservations', parseTask)
                    }
                    task = ctx.manageBatchOutputs(task, inputs, outputDirectory, '.xml', parseTask, stage.dependencies)
                }
                sourceSet.stageOutputs.extractLineageObservations = outputDirectory
                sourceSet.stageTasks.extractLineageObservations = task
                outputs << outputDirectory
                tasks << task
            }
            ctx.project.tasks.register(taskName, org.gradle.api.tasks.Sync) { t ->
                t.group = 'lineage'
                t.description = 'Collect configuration observations; reject output collisions.'
                t.dependsOn(tasks)
                outputs.each { t.from(ctx.fileProvider(it)) }
                t.into(ctx.project.file("${ctx.observeRoot}/configuration"))
                t.duplicatesStrategy = DuplicatesStrategy.FAIL
            }
            return taskName
        }
        def inputFiles = ctx.project.fileTree("${ctx.cfg.sourceRoot}/configuration") {
            include '**/*.xml'
        }
        def configurationTask = ctx.project.tasks.register(taskName, ctx.xsltTaskClass) {
            group = 'lineage'
            description = 'Generate stitched lineage configuration observations.'
            outputDir.set(ctx.project.file("${ctx.observeRoot}/configuration"))
            ctx.setFileProperty(delegate, 'stylesheet', ctx.uniformAsset('extractLineageObservations', 'implicitConfiguration',
                    '2.observe/xsl/config/configuration-prep.xsl'))
            source(inputFiles)
        }
        ctx.manageBatchOutputs(configurationTask, inputFiles, "${ctx.observeRoot}/configuration", '.xml')
    }
}
