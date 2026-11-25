package org.flowdigger.gradle.lineage.pipeline.step2.java

class Step2ObserveJavaTasksRegistrar {
    static List<String> register(def ctx) {
        def javaObserveTasks = []
        ctx.javaSourceSets.each { sourceSet ->
            def key = sourceSet.key.toString()
            def outputDirectory = ctx.sourceOutputDirectory(sourceSet, 'extractLineageObservations', "${ctx.observeRoot}/java/${key}")
            def parseTask = sourceSet.stageTasks.parseLineageSources
            def task = ctx.sourceReplacement(sourceSet, 'extractLineageObservations', outputDirectory, parseTask)
            if (task == null) {
                def inputs = ctx.project.files(ctx.fileProvider(sourceSet.stageOutputs.parseLineageSources)).asFileTree.matching {
                    include '**/*.xml', '**/*.xir'
                }
                task = ctx.project.tasks.register("observeJava${ctx.toTaskSuffix(key)}", ctx.xsltTaskClass) { t ->
                    t.group = 'lineage'
                    t.description = "Phase 2.observe Java semantic extraction for ${key}."
                    ctx.setFileProperty(t, 'stylesheet', ctx.sourceAsset(sourceSet, 'extractLineageObservations', 'observe',
                            '2.observe/xsl/java/javaflow-extract.xsl'))
                    t.source(inputs)
                    t.outputExtension.set('.xir')
                    t.outputFormat.set('beautified')
                    ctx.setFileProperty(t, 'outputDir', outputDirectory)
                    t.param('source-key', key)
                    t.params.put('source-root-uri', ctx.fileProvider(sourceSet.stageOutputs.parseLineageSources).map { File dir ->
                        def uri = dir.toURI().toString()
                        uri.endsWith('/') ? uri : uri + '/'
                    })
                    ctx.configureSourceTask(t, sourceSet, 'extractLineageObservations', parseTask)
                }
                task = ctx.manageBatchOutputs(task, inputs, outputDirectory, '.xir',
                        parseTask, ctx.sourceStage(sourceSet, 'extractLineageObservations').dependencies)
            }
            sourceSet.stageOutputs.extractLineageObservations = outputDirectory
            sourceSet.stageTasks.extractLineageObservations = task
            javaObserveTasks << task
        }
        javaObserveTasks
    }
}
