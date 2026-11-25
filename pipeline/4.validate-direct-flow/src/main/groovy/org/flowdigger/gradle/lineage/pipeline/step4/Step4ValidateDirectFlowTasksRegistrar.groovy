package org.flowdigger.gradle.lineage.pipeline.step4

import org.gradle.api.GradleException
import org.gradle.api.tasks.Sync

class Step4ValidateDirectFlowTasksRegistrar {
    static void register(def ctx) {
        def skipValidations = ctx.cfg.skipValidations as boolean
        def sqlInputs = ctx.project.file("${ctx.validateDirectFlowRoot}/inputs/sql")
        def javaInputs = ctx.project.file("${ctx.validateDirectFlowRoot}/inputs/java")
        def aggregateOutput = ctx.project.file("${ctx.validateDirectFlowRoot}/direct-flows.xml")
        ctx.cfg.sourceSets.findAll { it.stageOutputs.deriveDirectFlows != null }.each { sourceSet ->
            def key = sourceSet.key.toString()
            def suffix = ctx.toTaskSuffix(key)
            def outputDirectory = ctx.sourceOutputDirectory(sourceSet, 'validateDirectFlows',
                    "${ctx.validateDirectFlowRoot}/sources/${key}")
            def deriveTask = sourceSet.stageTasks.deriveDirectFlows
            def task = ctx.sourceReplacement(sourceSet, 'validateDirectFlows', outputDirectory, deriveTask)
            if (task == null) {
                def catalog = ctx.fileProvider(outputDirectory).map { new File(it, 'direct-flows.xml') }
                def emptyDirectory = ctx.project.file("${ctx.validateDirectFlowRoot}/empty")
                def directFlows = ctx.fileProvider(sourceSet.stageOutputs.deriveDirectFlows)
                def collectTask = ctx.project.tasks.register("collectSourceDirectFlows${suffix}", ctx.xsltTaskClass) { t ->
                    t.group = 'lineage'
                    t.description = "Collect direct-flow documents for ${key}."
                    ctx.setFileProperty(t, 'stylesheet', ctx.sourceAsset(sourceSet, 'validateDirectFlows', 'collect',
                            '4.validate-direct-flow/xsl/collect-direct-flows.xsl'))
                    ctx.setFileProperty(t, 'inputFile', ctx.sourceAsset(sourceSet, 'validateDirectFlows', 'seed',
                            '4.validate-direct-flow/xml/seed.xml'))
                    ctx.setFileProperty(t, 'outputFile', catalog)
                    t.outputFormat.set('beautified')
                    t.params.put('sql-uri', ctx.collectionUri(sourceSet.stageOutputs.deriveDirectFlows, '*.xml'))
                    t.params.put('java-uri', ctx.collectionUri(emptyDirectory, '*.xml'))
                    ctx.trackCollectionInput(t, sourceSet.stageOutputs.deriveDirectFlows, '**/*.xml')
                    t.doFirst {
                        [directFlows.get(), emptyDirectory].each { directory ->
                            if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
                                throw new GradleException("Cannot create direct-flow input directory ${directory}.")
                            }
                        }
                    }
                    ctx.configureSourceSubtask(t, sourceSet, 'validateDirectFlows', 'collect', deriveTask)
                }
                task = ctx.project.tasks.register("validateSourceDirectFlows${suffix}", ctx.schematronTaskClass) { t ->
                    t.group = 'lineage'
                    t.description = "Validate direct flows for ${key}."
                    ctx.setFileProperty(t, 'schema', ctx.sourceAsset(sourceSet, 'validateDirectFlows', 'schema',
                            '4.validate-direct-flow/schematron/direct-flow-validation.sch'))
                    t.source(catalog)
                    ctx.setFileProperty(t, 'outputDir', ctx.fileProvider(outputDirectory).map { new File(it, 'validation') })
                    t.failOnError.set(true)
                    t.expandText.set(true)
                    t.onlyIf { !skipValidations }
                    ctx.configureSourceTask(t, sourceSet, 'validateDirectFlows', collectTask)
                }
            }
            sourceSet.stageOutputs.validateDirectFlows = outputDirectory
            sourceSet.stageTasks.validateDirectFlows = task
        }

        ctx.project.tasks.register('stageDirectFlowInputs', Sync) { t ->
            t.group = 'lineage'
            t.description = 'Stage direct-flow outputs from all source sets.'
            t.dependsOn('deriveDirectFlows')
            t.into(ctx.project.file("${ctx.validateDirectFlowRoot}/inputs"))
            ctx.cfg.sourceSets.findAll { it.stageOutputs.validateDirectFlows != null }.each { sourceSet ->
                def bucket = sourceSet.parserKind == 'java' ? 'java' : 'sql'
                t.dependsOn(sourceSet.stageTasks.validateDirectFlows)
                t.from(ctx.fileProvider(sourceSet.stageOutputs.validateDirectFlows)) {
                    into("${bucket}/${sourceSet.key}")
                    include '**/*.xml'
                }
            }
        }
        ctx.project.tasks.register("collectDirectFlows", ctx.xsltTaskClass) {
            group = 'lineage'
            description = 'Collect SQL and Java direct flow docs into one canonical document.'
            dependsOn("stageDirectFlowInputs")
            doFirst {
                sqlInputs.mkdirs()
                javaInputs.mkdirs()
            }
            ctx.setFileProperty(delegate, 'stylesheet', ctx.uniformAsset('validateDirectFlows', 'collect', '4.validate-direct-flow/xsl/collect-direct-flows.xsl'))
            ctx.setFileProperty(delegate, 'inputFile', ctx.uniformAsset('validateDirectFlows', 'seed', '4.validate-direct-flow/xml/seed.xml'))
            ctx.setFileProperty(delegate, 'outputFile', aggregateOutput)
            outputExtension.set('.xml')
            outputFormat.set('beautified')
            param('sql-uri', ctx.toCollectionUri("${ctx.validateDirectFlowRoot}/inputs/sql", "*.xml"))
            param('java-uri', ctx.toCollectionUri("${ctx.validateDirectFlowRoot}/inputs/java", "*.xml"))
            ctx.trackCollectionInput(delegate, "${ctx.validateDirectFlowRoot}/inputs", '**/*.xml')
        }

        ctx.project.tasks.register("validateDirectFlows", ctx.schematronTaskClass) {
            group = 'lineage'
            description = 'Lifecycle stage: validateDirectFlows'
            dependsOn("deriveDirectFlows", "collectDirectFlows")
            ctx.setFileProperty(delegate, 'schema', ctx.uniformAsset('validateDirectFlows', 'schema', '4.validate-direct-flow/schematron/direct-flow-validation.sch'))
            source ctx.project.file("${ctx.validateDirectFlowRoot}/direct-flows.xml")
            outputDir.set(ctx.project.file(ctx.validateDirectFlowRoot))
            failOnError.set(true)
            expandText.set(true)
            onlyIf { !skipValidations }
            doFirst {
                logger.lifecycle("Running direct-flow Schematron validation (skipLineageValidations=${skipValidations}).")
            }
        }
    }
}
