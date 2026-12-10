package org.flowdigger.gradle.lineage.pipeline.step5

import groovy.xml.MarkupBuilder
import org.gradle.api.GradleException
import org.gradle.api.file.DuplicatesStrategy
import org.gradle.api.tasks.Sync

class Step5MergeTasksRegistrar {
    private static final Map<String, String> SQL_INDEX_ASSETS = [
            tableIndex: '2.observe/xsl/sql/table-procedure-indexer.xsl',
            procedureIndex: '2.observe/xsl/sql/index-procedures.xsl',
            callTree: '2.observe/xsl/sql/call-tree-indexer.xsl',
            tableSeed: '2.observe/xml/table-index.xml',
            procedureSeed: '2.observe/xml/procedure-index.xml',
            callTreeSeed: '2.observe/xml/call-tree.xml',
            indexCoordinator: '5.merge/xsl/sql-indexes.xsl'
    ]

    static void register(def ctx) {
        def sourceMerges = []
        ctx.cfg.sourceSets.findAll { it.stageOutputs.validateDirectFlows != null }.each { sourceSet ->
            def key = sourceSet.key.toString()
            def suffix = ctx.toTaskSuffix(key)
            def outputDirectory = ctx.sourceOutputDirectory(sourceSet, 'mergeDirectFlows', "${ctx.mergeRoot}/sources/${key}")
            def task = ctx.sourceReplacement(sourceSet, 'mergeDirectFlows', outputDirectory, 'validateDirectFlows')
            if (task == null) {
                def catalog = ctx.project.file("${ctx.mergeRoot}/inputs/${key}/direct-flows.xml")
                def emptyDirectory = ctx.project.file("${ctx.mergeRoot}/empty")
                def collectTask = ctx.project.tasks.register("collectValidatedDirectFlows${suffix}", ctx.xsltTaskClass) { t ->
                    t.group = 'lineage'
                    t.description = "Collect validated direct flows for ${key}."
                    ctx.setFileProperty(t, 'stylesheet', ctx.sourceAsset(sourceSet, 'mergeDirectFlows', 'collect',
                            '4.validate-direct-flow/xsl/collect-direct-flows.xsl'))
                    ctx.setFileProperty(t, 'inputFile', ctx.sourceAsset(sourceSet, 'mergeDirectFlows', 'seed',
                            '4.validate-direct-flow/xml/seed.xml'))
                    ctx.setFileProperty(t, 'outputFile', catalog)
                    t.params.put('sql-uri', ctx.collectionUri(sourceSet.stageOutputs.validateDirectFlows, '*.xml'))
                    t.params.put('java-uri', ctx.collectionUri(emptyDirectory, '*.xml'))
                    ctx.trackCollectionInput(t, sourceSet.stageOutputs.validateDirectFlows, '**/*.xml')
                    t.doFirst { emptyDirectory.mkdirs() }
                    ctx.configureSourceSubtask(t, sourceSet, 'mergeDirectFlows', 'collect', 'validateDirectFlows')
                }
                task = ctx.project.tasks.register("mergeSourceDirectFlows${suffix}", ctx.xsltTaskClass) { t ->
                    t.group = 'lineage'
                    t.description = "Merge direct flows for ${key}."
                    ctx.setFileProperty(t, 'stylesheet', ctx.sourceAsset(sourceSet, 'mergeDirectFlows', 'merge',
                            '5.merge/xsl/merge-direct-flows.xsl'))
                    ctx.setFileProperty(t, 'inputFile', catalog)
                    ctx.setFileProperty(t, 'outputFile', ctx.fileProvider(outputDirectory).map { new File(it, 'direct-flows.merged.xml') })
                    if (sourceSet.parserKind in ['plsql', 'tsql']) t.dependsOn('buildSqlIndicesForStitch')
                    ctx.configureSourceTask(t, sourceSet, 'mergeDirectFlows', collectTask)
                }
            }
            sourceSet.stageOutputs.mergeDirectFlows = outputDirectory
            sourceSet.stageTasks.mergeDirectFlows = task
            sourceMerges << task
        }

        registerSqlIndices(ctx)

        ctx.project.tasks.register('stageMergedDirectFlowInputs', Sync) { t ->
            t.group = 'lineage'
            t.description = 'Stage merged direct flows from all source sets.'
            t.dependsOn(sourceMerges)
            t.into(ctx.project.file("${ctx.mergeRoot}/inputs/merged"))
            ctx.cfg.sourceSets.findAll { it.stageOutputs.mergeDirectFlows != null }.each { sourceSet ->
                t.from(ctx.fileProvider(sourceSet.stageOutputs.mergeDirectFlows)) {
                    into(sourceSet.key.toString())
                    include '**/*.xml'
                    exclude 'sql-index/**'
                }
            }
        }
        def mergedInputsDirectory = ctx.project.file("${ctx.mergeRoot}/inputs/merged")
        def emptyDirectory = ctx.project.file("${ctx.mergeRoot}/empty")
        ctx.project.tasks.register('collectMergedDirectFlows', ctx.xsltTaskClass) { t ->
            t.group = 'lineage'
            t.description = 'Collect per-source merged flows for the uniform pipeline.'
            t.dependsOn('stageMergedDirectFlowInputs')
            ctx.setFileProperty(t, 'stylesheet', ctx.uniformAsset('mergeDirectFlows', 'collect', '4.validate-direct-flow/xsl/collect-direct-flows.xsl'))
            ctx.setFileProperty(t, 'inputFile', ctx.uniformAsset('mergeDirectFlows', 'seed', '4.validate-direct-flow/xml/seed.xml'))
            ctx.setFileProperty(t, 'outputFile', "${ctx.mergeRoot}/direct-flows.catalog.xml")
            t.param('sql-uri', ctx.toCollectionUri("${ctx.mergeRoot}/inputs/merged", '*.xml'))
            t.param('java-uri', ctx.toCollectionUri("${ctx.mergeRoot}/empty", '*.xml'))
            ctx.trackCollectionInput(t, "${ctx.mergeRoot}/inputs/merged", '**/*.xml')
            t.doFirst {
                mergedInputsDirectory.mkdirs()
                emptyDirectory.mkdirs()
            }
        }
        ctx.project.tasks.register('mergeDirectFlows', ctx.xsltTaskClass) { t ->
            t.group = 'lineage'
            t.description = 'Lifecycle stage: mergeDirectFlows'
            t.dependsOn('validateDirectFlows', 'collectMergedDirectFlows')
            ctx.setFileProperty(t, 'stylesheet', ctx.uniformAsset('mergeDirectFlows', 'merge', '5.merge/xsl/merge-direct-flows.xsl'))
            ctx.setFileProperty(t, 'inputFile', "${ctx.mergeRoot}/direct-flows.catalog.xml")
            ctx.setFileProperty(t, 'outputFile', "${ctx.mergeRoot}/direct-flows.merged.xml")
            t.outputExtension.set('.xml')
            t.outputFormat.set('beautified')
            t.finalizedBy('computeLineageReachability')
        }
        ctx.project.tasks.register('computeLineageReachability', ctx.xsltTaskClass) { t ->
            t.group = 'lineage'
            t.description = 'Compute entry-to-store reachability over merged direct flows.'
            t.dependsOn('mergeDirectFlows')
            ctx.setFileProperty(t, 'stylesheet', ctx.uniformAsset('mergeDirectFlows', 'reachability', '5.merge/xsl/lineage-reachability.xsl'))
            ctx.setFileProperty(t, 'inputFile', "${ctx.mergeRoot}/direct-flows.merged.xml")
            ctx.setFileProperty(t, 'outputFile', "${ctx.mergeRoot}/lineage-reachability.xml")
            t.param('max-rounds-param', (ctx.cfg.reachabilityMaxRounds ?: 1000).toString())
        }
    }

    private static void registerSqlIndices(def ctx) {
        def builtIn = ctx.sqlSourceSets.findAll { ctx.sourceStage(it, 'mergeDirectFlows').replacementTask == null }
        def custom = ctx.sqlSourceSets.findAll { ctx.sourceStage(it, 'mergeDirectFlows').replacementTask != null }
        if (!builtIn.isEmpty()) {
            def indexInput = ctx.project.file("${ctx.mergeRoot}/sql-observations")
            def generatedIndex = ctx.project.file("${ctx.mergeRoot}/generated-index")
            def configuration = ctx.project.file("${ctx.mergeRoot}/sql-index-sources.xml")
            def entries = builtIn.collect { sourceSet ->
                def resolved = SQL_INDEX_ASSETS.collectEntries { key, path ->
                    [(key): ctx.fileProvider(ctx.sourceAsset(sourceSet, 'mergeDirectFlows', key, path))]
                }
                [key: sourceSet.key.toString(), assets: resolved, dependencies: ctx.sourceStage(sourceSet, 'mergeDirectFlows').dependencies]
            }
            ctx.project.tasks.register('stageSqlIndexObservations', Sync) { t ->
                t.group = 'lineage'
                t.description = 'Combine SQL observations from all built-in source strategies.'
                t.into(indexInput)
                builtIn.each { sourceSet ->
                    t.dependsOn(sourceSet.stageTasks.extractLineageObservations)
                    t.from(ctx.fileProvider(sourceSet.stageOutputs.extractLineageObservations)) {
                        into(sourceSet.key.toString())
                        include '**/*.xir'
                    }
                }
            }
            ctx.project.tasks.register('writeSqlIndexConfiguration') { t ->
                t.group = 'lineage'
                t.description = 'Resolve SQL index assets for each source set.'
                entries.each { entry ->
                    t.inputs.files(entry.assets.values())
                    t.dependsOn(entry.dependencies)
                }
                t.outputs.file(configuration)
                t.doLast {
                    def coordinators = entries.collect { it.assets.indexCoordinator.get().canonicalFile }.unique()
                    if (coordinators.size() != 1) {
                        throw new GradleException("SQL source sets must use one indexCoordinator stylesheet: ${coordinators}")
                    }
                    configuration.parentFile.mkdirs()
                    configuration.withWriter('UTF-8') { writer ->
                        def xml = new MarkupBuilder(writer)
                        xml.sources {
                            entries.each { entry ->
                                def attrs = [key: entry.key]
                                entry.assets.findAll { key, value -> key != 'indexCoordinator' }.each { key, value ->
                                    attrs[key] = value.get().toURI().toString()
                                }
                                source(attrs)
                            }
                        }
                    }
                }
            }
            ctx.project.tasks.register('generateSqlIndices', ctx.xsltTaskClass) { t ->
                t.group = 'lineage'
                t.description = 'Build schema-isolated call trees and procedure/table indexes.'
                t.dependsOn('stageSqlIndexObservations', 'writeSqlIndexConfiguration')
                ctx.setFileProperty(t, 'stylesheet', entries[0].assets.indexCoordinator)
                ctx.setFileProperty(t, 'inputFile', ctx.asset('2.observe/xml/table-index.xml'))
                ctx.setFileProperty(t, 'outputFile', new File(generatedIndex, 'manifest.xml'))
                t.outputs.dir(generatedIndex)
                t.param('input-uri', ctx.toCollectionUri(indexInput.absolutePath, '*.xir'))
                t.param('collection-base-uri', indexInput.toURI().toString())
                t.param('configuration-uri', configuration.toURI().toString())
                t.inputs.file(configuration)
                ctx.trackCollectionInput(t, indexInput, '**/*.xir')
                t.doFirst {
                    indexInput.mkdirs()
                    generatedIndex.mkdirs()
                    (generatedIndex.listFiles() ?: []).findAll {
                        it.isFile() && it.name ==~ /(call-tree|procedure|table-index)\..*\.xml/
                    }.each { file ->
                        if (!file.delete()) throw new GradleException("Cannot replace SQL index ${file}.")
                    }
                }
            }
        }
        if (ctx.cfg.sqlEnabled) {
            def destination = ctx.project.file(ctx.sqlIndexRoot)
            ctx.project.tasks.register('assembleSqlIndices', Sync) { t ->
                t.group = 'lineage'
                t.description = 'Collect schema indexes from built-in and custom SQL stages.'
                t.into(destination)
                t.duplicatesStrategy = DuplicatesStrategy.FAIL
                if (!builtIn.isEmpty()) {
                    t.dependsOn('generateSqlIndices')
                    t.from(ctx.project.file("${ctx.mergeRoot}/generated-index")) {
                        include 'call-tree.*.xml', 'procedure.*.xml', 'table-index.*.xml'
                    }
                }
                custom.each { sourceSet ->
                    t.dependsOn(sourceSet.stageTasks.mergeDirectFlows)
                    def sourceName = sourceSet.name.toString()
                    def indexDirectory = ctx.fileProvider(sourceSet.stageOutputs.mergeDirectFlows).map { new File(it, 'sql-index') }
                    t.from(indexDirectory) {
                        include 'call-tree.*.xml', 'call-tree.*.xir', 'procedure.*.xml', 'procedure.*.xir',
                                'table-index.*.xml', 'table-index.*.xir'
                    }
                    t.doFirst {
                        def directory = indexDirectory.get()
                        ['call-tree', 'procedure', 'table-index'].each { prefix ->
                            if (!directory.isDirectory() || !directory.listFiles().any {
                                it.isFile() && it.name.startsWith("${prefix}.") && (it.name.endsWith('.xml') || it.name.endsWith('.xir'))
                            }) {
                                throw new GradleException("Custom SQL merge for '${sourceName}' must produce ${prefix}.<schema>.{xml,xir} under ${directory}.")
                            }
                        }
                    }
                }
                t.doLast {
                    def files = destination.listFiles()?.findAll { it.isFile() } ?: []
                    def collisions = files.groupBy { it.name.replaceFirst(/\.(xml|xir)$/, '') }
                            .findAll { key, values -> values.size() > 1 }.keySet()
                    if (!collisions.isEmpty()) {
                        throw new GradleException("Conflicting SQL index outputs: ${collisions.join(', ')}")
                    }
                }
            }
        }
        ctx.project.tasks.register('buildSqlIndicesForStitch') { t ->
            t.group = 'lineage'
            t.description = 'Build SQL index artifacts required by stitching.'
            t.dependsOn('extractLineageObservations')
            if (ctx.cfg.sqlEnabled) t.dependsOn('assembleSqlIndices')
        }
    }
}
