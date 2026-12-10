package org.flowdigger.gradle.lineage.pipeline.step2.sql

import groovy.json.JsonOutput
import org.gradle.api.tasks.Sync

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
                    t.outputFormat.convention('beautified')
                    ctx.setFileProperty(t, 'outputDir', outputDirectory)
                    ctx.configureSourceTask(t, sourceSet, 'extractLineageObservations', parseTask)
                    ctx.configureXirOutput(t, ctx.sourceStage(sourceSet, 'extractLineageObservations'), null,
                            ctx.builtInSourceTransforms(sourceSet), 'custom SQL transforms have no proven whitespace policy')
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
                t.outputFormat.convention('beautified')
                t.param('schema-names', (sourceSet.configuredSqlSchemas as List).join('|'))
                t.param('schema-aliases', JsonOutput.toJson(sourceSet.schemaAliases))
                t.param('source-key', key)
                t.params.put('source-root-uri', ctx.fileProvider(outputDirectory).map { File dir ->
                    def uri = dir.toURI().toString()
                    uri.endsWith('/') ? uri : uri + '/'
                })
                ctx.configureSourceSubtask(t, sourceSet, 'extractLineageObservations', 'normalizeDomain')
                ctx.configureXirOutput(t, ctx.sourceStage(sourceSet, 'extractLineageObservations'), 'normalizeDomain',
                        ctx.builtInSourceTransforms(sourceSet), 'custom SQL transforms have no proven whitespace policy')
            }
            normalizedTask = ctx.manageBatchOutputs(normalizedTask, normalizedInputs, normalizedDirectory, '.xir',
                    rawTask, ctx.sourceStage(sourceSet, 'extractLineageObservations').dependencies)
            sourceSet.stageOutputs.extractLineageObservations = normalizedDirectory
            sourceSet.stageTasks.extractLineageObservations = normalizedTask
            sqlObserveTasks << normalizedTask
        }
        if (ctx.sqlSourceSets.isEmpty()) return sqlObserveTasks

        def originals = ctx.sqlSourceSets.collect { sourceSet ->
            [sourceSet: sourceSet, key: sourceSet.key.toString(),
             directory: sourceSet.stageOutputs.extractLineageObservations,
             task: sourceSet.stageTasks.extractLineageObservations]
        }
        def staged = ctx.project.file("${ctx.observeRoot}/sql-selection-input")
        def selection = ctx.project.file("${ctx.observeRoot}/sql-selection.xml")
        def stage = ctx.project.tasks.register('stageSqlObservationsForSelection', Sync) { t ->
            t.group = 'lineage'
            t.description = 'Stage SQL observations for deterministic definition selection.'
            t.into(staged)
            originals.each { entry ->
                t.dependsOn(entry.task)
                t.from(ctx.fileProvider(entry.directory)) {
                    into(entry.key)
                    include '**/*.xir'
                }
            }
        }
        def select = ctx.project.tasks.register('selectSqlDefinitions', ctx.xsltTaskClass) { t ->
            t.group = 'lineage'
            t.description = 'Select SQL definitions using alphabetical source paths.'
            t.dependsOn(stage)
            ctx.setFileProperty(t, 'stylesheet', ctx.asset('2.observe/xsl/sql/select-definitions.xsl'))
            ctx.setFileProperty(t, 'inputFile', ctx.asset('2.observe/xml/table-index.xml'))
            ctx.setFileProperty(t, 'outputFile', selection)
            t.param('input-uri', ctx.toCollectionUri(staged.absolutePath, '*.xir'))
            def uri = staged.toURI().toString()
            t.param('root-uri', uri.endsWith('/') ? uri : uri + '/')
            ctx.trackCollectionInput(t, staged, '**/*.xir')
            t.doFirst { staged.mkdirs() }
        }
        def filteredTasks = []
        originals.each { entry ->
            def key = entry.key
            def inputs = ctx.project.files(ctx.fileProvider(entry.directory)).asFileTree.matching { include '**/*.xir' }
            def outputDirectory = "${ctx.observeRoot}/selected-sql/${key}"
            def filtered = ctx.project.tasks.register("filterSqlDefinitions${ctx.toTaskSuffix(key)}", ctx.xsltTaskClass) { t ->
                t.group = 'lineage'
                t.description = "Discard superseded SQL definitions for ${key}."
                t.dependsOn(select)
                ctx.setFileProperty(t, 'stylesheet', ctx.asset('2.observe/xsl/sql/filter-definitions.xsl'))
                t.source(inputs)
                ctx.setFileProperty(t, 'outputDir', outputDirectory)
                t.outputExtension.set('.xir')
                t.outputFormat.convention('beautified')
                t.param('selection-uri', selection.toURI().toString())
                t.param('source-key', key)
                t.param('strip-observation-indentation', ctx.builtInSourceTransforms(entry.sourceSet).toString())
                t.params.put('source-root-uri', ctx.fileProvider(entry.directory).map { File dir ->
                    def uri = dir.toURI().toString()
                    uri.endsWith('/') ? uri : uri + '/'
                })
                t.inputs.file(selection)
                ctx.configureSourceSubtask(t, entry.sourceSet, 'extractLineageObservations', 'filterDefinitions')
                ctx.configureXirOutput(t, ctx.sourceStage(entry.sourceSet, 'extractLineageObservations'), 'filterDefinitions',
                        ctx.builtInSourceTransforms(entry.sourceSet), 'custom SQL transforms have no proven whitespace policy')
            }
            filtered = ctx.manageBatchOutputs(filtered, inputs, outputDirectory, '.xir', select)
            entry.sourceSet.stageOutputs.extractLineageObservations = outputDirectory
            entry.sourceSet.stageTasks.extractLineageObservations = filtered
            filteredTasks << filtered
        }
        filteredTasks
    }
}
