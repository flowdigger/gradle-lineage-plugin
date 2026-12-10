package org.flowdigger.gradle.lineage.pipeline.step3

import org.gradle.api.GradleException
import org.gradle.api.tasks.Sync

class Step3DirectFlowTasksRegistrar {
    static void register(def ctx) {
        def systemId = (ctx.cfg.systemId ?: '').toString()
        def tasks = []
        ctx.sqlSourceSets.each { sourceSet ->
            def key = sourceSet.key.toString()
            def outputDirectory = ctx.sourceOutputDirectory(sourceSet, 'deriveDirectFlows', "${ctx.directFlowRoot}/sql/${key}")
            def observeTask = sourceSet.stageTasks.extractLineageObservations
            def task = ctx.sourceReplacement(sourceSet, 'deriveDirectFlows', outputDirectory, observeTask)
            if (task == null) {
                def inputs = ctx.project.files(ctx.fileProvider(sourceSet.stageOutputs.extractLineageObservations)).asFileTree.matching {
                    include '**/*.xir'
                }
                task = ctx.project.tasks.register("deriveSqlDirectFlows${ctx.toTaskSuffix(key)}", ctx.xsltTaskClass) { t ->
                    t.group = 'lineage'
                    t.description = "Phase 3.direct-flow SQL direct flow derivation for ${key}."
                    ctx.setFileProperty(t, 'stylesheet', ctx.sourceAsset(sourceSet, 'deriveDirectFlows', 'directFlow',
                            '3.direct-flow/xsl/direct-flow-sql.xsl'))
                    t.source(inputs)
                    ctx.setFileProperty(t, 'outputDir', outputDirectory)
                    t.outputExtension.set('.xml')
                    t.outputFormat.set('beautified')
                    if (systemId) t.param('system-id', systemId)
                    ctx.configureSourceTask(t, sourceSet, 'deriveDirectFlows', observeTask)
                }
                task = ctx.manageBatchOutputs(task, inputs, outputDirectory, '.xml',
                        observeTask, ctx.sourceStage(sourceSet, 'deriveDirectFlows').dependencies)
            }
            sourceSet.stageOutputs.deriveDirectFlows = outputDirectory
            sourceSet.stageTasks.deriveDirectFlows = task
            tasks << task
        }

        def javaResolutionRoot = ctx.project.file("${ctx.directFlowRoot}/java-observations")
        def stageJavaObservations = null
        if (!ctx.javaSourceSets.isEmpty()) {
            stageJavaObservations = ctx.project.tasks.register('stageJavaObservationsForResolution', Sync) { t ->
                t.group = 'lineage'
                t.description = 'Make Java method observations from all source sets available for call resolution.'
                t.into(javaResolutionRoot)
                ctx.javaSourceSets.each { sourceSet ->
                    t.dependsOn(sourceSet.stageTasks.extractLineageObservations)
                    t.from(ctx.fileProvider(sourceSet.stageOutputs.extractLineageObservations)) {
                        into(sourceSet.key.toString())
                        include '**/*.xir'
                    }
                }
            }
        }
        ctx.javaSourceSets.each { sourceSet ->
            def key = sourceSet.key.toString()
            def suffix = ctx.toTaskSuffix(key)
            def outputDirectory = ctx.sourceOutputDirectory(sourceSet, 'deriveDirectFlows', "${ctx.directFlowRoot}/java/${key}")
            def observeTask = sourceSet.stageTasks.extractLineageObservations
            def task = ctx.sourceReplacement(sourceSet, 'deriveDirectFlows', outputDirectory, observeTask)
            if (task == null) {
                def mergedFile = ctx.fileProvider(outputDirectory).map { new File(it, "${key}.seed.xml") }
                def resultFile = ctx.fileProvider(outputDirectory).map { new File(it, "direct-flow.${key}.xml") }
                def observations = ctx.fileProvider(sourceSet.stageOutputs.extractLineageObservations)
                def mergeTask = ctx.project.tasks.register("mergeJavaFlows${suffix}", ctx.xsltTaskClass) { t ->
                    t.group = 'lineage'
                    t.description = "Merge Java flow graphs for ${key}."
                    ctx.setFileProperty(t, 'stylesheet', ctx.sourceAsset(sourceSet, 'deriveDirectFlows', 'mergeJava',
                            '3.direct-flow/xsl/javaflow-merge.xsl'))
                    ctx.setFileProperty(t, 'inputFile', ctx.sourceAsset(sourceSet, 'deriveDirectFlows', 'seed',
                            '3.direct-flow/xml/seed.xml'))
                    ctx.setFileProperty(t, 'outputFile', mergedFile)
                    t.outputFormat.set('beautified')
                    t.params.put('input-uri', ctx.collectionUri(sourceSet.stageOutputs.extractLineageObservations, '*.xir'))
                    t.param('resolution-uri', ctx.toCollectionUri(javaResolutionRoot.toString(), '*.xir'))
                    def ownUri = new File(javaResolutionRoot, key).toURI().toString()
                    t.param('resolution-own-uri', ownUri.endsWith('/') ? ownUri : ownUri + '/')
                    ctx.trackCollectionInput(t, sourceSet.stageOutputs.extractLineageObservations, '**/*.xir')
                    ctx.trackCollectionInput(t, javaResolutionRoot, '**/*.xir')
                    t.doFirst {
                        [observations.get(), javaResolutionRoot].each { directory ->
                            if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
                                throw new GradleException("Cannot create Java observation directory ${directory}.")
                            }
                        }
                    }
                    ctx.configureSourceSubtask(t, sourceSet, 'deriveDirectFlows', 'mergeJava', observeTask, stageJavaObservations)
                }

                def catalogFile = ctx.fileProvider(outputDirectory).map { new File(it, 'flow-catalog.xml') }
                def catalogFiles = (sourceSet.catalogFiles ?: []).collect { ctx.project.file(it) }
                def catalogTask = ctx.project.tasks.register("mergeJavaFlowCatalog${suffix}", ctx.xsltTaskClass) { t ->
                    t.group = 'lineage'
                    t.description = "Merge and validate the Java flow catalog for ${key}."
                    ctx.setFileProperty(t, 'stylesheet', ctx.sourceAsset(sourceSet, 'deriveDirectFlows', 'flowCatalogMerge',
                            '3.direct-flow/xsl/java-flow-catalog-merge.xsl'))
                    ctx.setFileProperty(t, 'inputFile', ctx.sourceAsset(sourceSet, 'deriveDirectFlows', 'flowCatalog',
                            '3.direct-flow/xml/java/flow-catalog.xml'))
                    ctx.setFileProperty(t, 'outputFile', catalogFile)
                    t.outputFormat.set('beautified')
                    t.param('catalog-uris', catalogFiles.collect { it.toURI().toString() }.join(' '))
                    t.inputs.files(catalogFiles).withPropertyName('flowCatalogs')
                    ctx.configureSourceSubtask(t, sourceSet, 'deriveDirectFlows', 'flowCatalog', observeTask)
                }
                def packageComponents = (sourceSet.packageComponents ?: [:]).collect { pkg, comp -> "${pkg}=${comp}" }.sort().join(';')
                def defaultSchema = ((sourceSet.sqlSchemaNames ?: []) as List)[0]?.toString() ?: ''

                task = ctx.project.tasks.register("deriveJavaDirectFlows${suffix}", ctx.xsltTaskClass) { t ->
                    t.group = 'lineage'
                    t.description = "Phase 3.direct-flow Java direct flow derivation for ${key}."
                    ctx.setFileProperty(t, 'stylesheet', ctx.sourceAsset(sourceSet, 'deriveDirectFlows', 'directFlow',
                            '3.direct-flow/xsl/direct-flow-java-merged.xsl'))
                    ctx.setFileProperty(t, 'inputFile', mergedFile)
                    ctx.setFileProperty(t, 'outputFile', resultFile)
                    if (systemId) t.param('system-id', systemId)
                    t.params.put('flow-catalog-uri', catalogFile.map { it.toURI().toString() })
                    t.inputs.file(catalogFile).withPropertyName('flowCatalog')
                    t.param('component', (sourceSet.component ?: '').toString())
                    t.param('package-components', packageComponents)
                    t.param('default-schema', defaultSchema)
                    t.dependsOn(catalogTask)
                    ctx.configureSourceTask(t, sourceSet, 'deriveDirectFlows', mergeTask)
                }
            }
            sourceSet.stageOutputs.deriveDirectFlows = outputDirectory
            sourceSet.stageTasks.deriveDirectFlows = task
            tasks << task
        }

        ctx.cfg.sourceSets.findAll { it.parserKind == 'custom' }.each { sourceSet ->
            def outputDirectory = ctx.sourceOutputDirectory(sourceSet, 'deriveDirectFlows',
                    "${ctx.directFlowRoot}/custom/${sourceSet.key}")
            def task = ctx.sourceReplacement(sourceSet, 'deriveDirectFlows', outputDirectory,
                    sourceSet.stageTasks.extractLineageObservations)
            if (task == null) {
                throw new GradleException("Custom profile '${sourceSet.profile}' must replace deriveDirectFlows for sourceSet '${sourceSet.name}'.")
            }
            sourceSet.stageOutputs.deriveDirectFlows = outputDirectory
            sourceSet.stageTasks.deriveDirectFlows = task
            tasks << task
        }

        ctx.project.tasks.register('deriveDirectFlows') {
            group = 'lineage'
            description = 'Lifecycle stage: deriveDirectFlows'
            dependsOn('extractLineageObservations')
            dependsOn(tasks)
        }
    }
}
