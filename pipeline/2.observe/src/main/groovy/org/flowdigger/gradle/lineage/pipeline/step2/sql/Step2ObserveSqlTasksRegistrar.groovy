package org.flowdigger.gradle.lineage.pipeline.step2.sql

class Step2ObserveSqlTasksRegistrar {
    static List<String> register(def ctx) {
        def sqlObserveTasks = []
        ctx.sqlSourceSets.each { sourceSet ->
            def key = sourceSet.key.toString()
            def outputDirectory = ctx.sourceOutputDirectory(sourceSet, 'extractLineageObservations', "${ctx.observeRoot}/raw-sql/${key}")
            def parseTask = sourceSet.stageTasks.parseLineageSources
            def task = ctx.sourceReplacement(sourceSet, 'extractLineageObservations', outputDirectory, parseTask)
            if (task == null) {
                def inputs = ctx.project.files(ctx.fileProvider(sourceSet.stageOutputs.parseLineageSources)).asFileTree.matching {
                    include '**/*.xml', '**/*.xir'
                }
                task = ctx.project.tasks.register("observeSql${ctx.toTaskSuffix(key)}", ctx.xsltTaskClass) { t ->
                    t.group = 'lineage'
                    t.description = "Phase 2.observe SQL semantic extraction for ${key}."
                    def defaultStylesheet = sourceSet.parserKind == 'tsql' ?
                            '2.observe/xsl/tsql/extract.xsl' : '2.observe/xsl/sql/extract.xsl'
                    ctx.setFileProperty(t, 'stylesheet', ctx.sourceAsset(sourceSet, 'extractLineageObservations', 'observe', defaultStylesheet))
                    t.source(inputs)
                    t.outputExtension.set('.xir')
                    t.outputFormat.set('beautified')
                    ctx.setFileProperty(t, 'outputDir', outputDirectory)
                    ctx.configureSourceTask(t, sourceSet, 'extractLineageObservations', parseTask)
                }
                task = ctx.manageBatchOutputs(task, inputs, outputDirectory, '.xir',
                        parseTask, ctx.sourceStage(sourceSet, 'extractLineageObservations').dependencies)
            }
            def rawTask = task
            def normalizedDirectory = "${ctx.observeRoot}/sql/${key}"
            def normalizedInputs = ctx.project.files(ctx.fileProvider(outputDirectory)).asFileTree.matching { include '**/*.xir' }
            def normalizedTask = ctx.project.tasks.register("normalizeSqlDomain${ctx.toTaskSuffix(key)}", ctx.xsltTaskClass) { t ->
                t.group = 'lineage'
                t.description = "Isolate SQL observations by schema for ${key}."
                t.dependsOn(rawTask)
                ctx.setFileProperty(t, 'stylesheet', ctx.sourceAsset(sourceSet, 'extractLineageObservations',
                        'normalizeDomain', '2.observe/xsl/sql/normalize-domain.xsl'))
                t.source(normalizedInputs)
                ctx.setFileProperty(t, 'outputDir', normalizedDirectory)
                t.outputExtension.set('.xir')
                t.outputFormat.set('beautified')
                t.param('schema-names', (sourceSet.configuredSqlSchemas as List).join('|'))
                t.param('source-key', key)
                t.params.put('source-root-uri', ctx.fileProvider(outputDirectory).map { File dir ->
                    def uri = dir.toURI().toString()
                    uri.endsWith('/') ? uri : uri + '/'
                })
                ctx.configureSourceSubtask(t, sourceSet, 'extractLineageObservations', 'normalizeDomain')
            }
            normalizedTask = ctx.manageBatchOutputs(normalizedTask, normalizedInputs, normalizedDirectory, '.xir',
                    rawTask, ctx.sourceStage(sourceSet, 'extractLineageObservations').dependencies)
            sourceSet.stageOutputs.extractLineageObservations = normalizedDirectory
            sourceSet.stageTasks.extractLineageObservations = normalizedTask
            sqlObserveTasks << normalizedTask
        }
        sqlObserveTasks
    }
}
