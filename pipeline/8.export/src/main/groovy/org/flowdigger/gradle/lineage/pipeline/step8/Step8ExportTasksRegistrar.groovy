package org.flowdigger.gradle.lineage.pipeline.step8

import org.gradle.api.GradleException
import org.gradle.api.tasks.Sync

class Step8ExportTasksRegistrar {
    static void register(def ctx) {
        def exportDir = ctx.fileProvider(ctx.uniformOutputs.exportLineageArtifacts)
        def validationDir = ctx.fileProvider(ctx.uniformOutputs.validateLineage)
        def stitchedFile = ctx.fileProvider(ctx.uniformOutputs.stitchLineage)
        def appXirDir = exportDir.map { new File(it, 'lineage/app/xir') }
        def appGraphDir = exportDir.map { new File(it, 'app/graphml') }
        def appRdfDir = exportDir.map { new File(it, 'app/rdf') }
        def appJsonDir = exportDir.map { new File(it, 'app/json') }
        def jsonDir = exportDir.map { new File(it, 'json') }
        def graphDir = exportDir.map { new File(it, 'graph') }
        def graphmlOutput = ctx.fileProvider(ctx.uniformOutputs.exportGraphML)
        def rdfOutput = ctx.fileProvider(ctx.uniformOutputs.exportRDF)
        def appXirFiles = ctx.project.files(appXirDir).asFileTree.matching { include '**/*.xir' }
        def exportDependencies = ctx.cfg.uniformStages.exportLineageArtifacts?.dependencies ?: []

        def carryXir = ctx.project.tasks.register('stageAppXirToExport', Sync) {
            group = 'lineage'
            dependsOn('carryAppXirToValidation', 'validateLineage')
            from(validationDir.map { new File(it, 'lineage/app/xir') })
            into(appXirDir)
            include '**/*.xir'
        }
        def carryText = ctx.project.tasks.register('stageAppTextToExport', Sync) {
            group = 'lineage'
            dependsOn('carryAppXirToValidation', 'validateLineage')
            from(validationDir.map { new File(it, 'lineage/app/xir') })
            into(exportDir.map { new File(it, 'lineage/app/txt') })
            include '**/*.xir'
            rename '(.*)\\.xir', '$1.xir.txt'
        }
        ctx.project.tasks.register('carryAppXirToExport') {
            group = 'lineage'
            description = 'Carry per-processor app lineage artifacts from validation phase.'
            dependsOn(carryXir, carryText)
        }

        def graphmlReplacement = ctx.uniformReplacement('exportGraphML', graphmlOutput, false, 'validateLineage')
        if (graphmlReplacement != null) {
            ctx.project.tasks.register('exportGraphML') {
                group = 'lineage'
                description = 'Lifecycle stage: exportGraphML'
                dependsOn(graphmlReplacement)
            }
        } else {
            ctx.project.tasks.register('exportGraphML', ctx.xsltTaskClass) { t ->
                t.group = 'lineage'
                t.description = 'Lifecycle stage: exportGraphML'
                t.dependsOn('validateLineage')
                ctx.setFileProperty(t, 'stylesheet', ctx.uniformAsset('exportGraphML', 'stylesheet', '8.export/xsl/stitched-to-graphml.xsl'))
                ctx.setFileProperty(t, 'inputFile', stitchedFile)
                ctx.setFileProperty(t, 'outputFile', graphmlOutput)
                t.outputExtension.set('.graphml')
                t.outputFormat.set('beautified')
                ctx.configureUniformTask(t, 'exportGraphML')
            }
        }

        def rdfReplacement = ctx.uniformReplacement('exportRDF', rdfOutput, false, 'validateLineage')
        if (rdfReplacement != null) {
            ctx.project.tasks.register('exportRDF') {
                group = 'lineage'
                description = 'Lifecycle stage: exportRDF'
                dependsOn(rdfReplacement)
            }
        } else {
            ctx.project.tasks.register('exportRDF', ctx.xsltTaskClass) { t ->
                t.group = 'lineage'
                t.description = 'Lifecycle stage: exportRDF'
                t.dependsOn('validateLineage')
                ctx.setFileProperty(t, 'stylesheet', ctx.uniformAsset('exportRDF', 'stylesheet', '8.export/xsl/stitched-to-rdf.xsl'))
                ctx.setFileProperty(t, 'inputFile', stitchedFile)
                ctx.setFileProperty(t, 'outputFile', rdfOutput)
                t.outputExtension.set('.rdf')
                t.outputFormat.set('beautified')
                ctx.configureUniformTask(t, 'exportRDF')
            }
        }

        def stageGraphml = stageExport(ctx, 'stageUniformGraphML', 'exportGraphML', graphmlOutput,
                exportDir.map { new File(it, 'graphml/lineage.graphml') })
        def stageRdf = stageExport(ctx, 'stageUniformRDF', 'exportRDF', rdfOutput,
                exportDir.map { new File(it, 'rdf/lineage.rdf') })
        ctx.project.tasks.register('exportJsonForGraph', ctx.xsltTaskClass) { t ->
            t.group = 'lineage'
            t.description = 'Export JSON projection for graph layout consumer.'
            t.dependsOn('validateLineage')
            ctx.setFileProperty(t, 'stylesheet', ctx.uniformAsset('exportLineageArtifacts', 'json', '8.export/xsl/stitched-to-json.xsl'))
            ctx.setFileProperty(t, 'inputFile', stitchedFile)
            ctx.setFileProperty(t, 'outputFile', jsonDir.map { new File(it, 'lineage.json') })
            ctx.configureUniformSubtask(t, 'exportLineageArtifacts', 'json')
        }

        ctx.project.tasks.register('addLayout', ctx.pythonRunnerTaskClass) { t ->
            t.group = 'lineage'
            t.description = 'Add graph layout enrichment to exported lineage JSON files.'
            t.dependsOn('exportJsonForGraph')
            configurePythonAssets(ctx, t, 'layoutScript', '8.export/python/main.py')
            t.workDir = graphDir.get()
            t.args = [jsonDir.get().absolutePath, graphDir.get().absolutePath] as String[]
            ctx.configureUniformSubtask(t, 'exportLineageArtifacts', 'layout')
        }

        def appGraphmlTask = ctx.project.tasks.register('exportAppGraphML', ctx.xsltTaskClass) { t ->
            t.group = 'lineage'
            t.description = 'Export per-processor GraphML projections from app lineage artifacts.'
            t.dependsOn('carryAppXirToExport')
            ctx.setFileProperty(t, 'stylesheet', ctx.uniformAsset('exportLineageArtifacts', 'appGraphML', '8.export/xsl/app-to-graphml.xsl'))
            t.source(appXirFiles)
            ctx.setFileProperty(t, 'outputDir', appGraphDir)
            t.outputExtension.set('.graphml')
            t.outputFormat.set('beautified')
            ctx.configureUniformSubtask(t, 'exportLineageArtifacts', 'appGraphML')
        }
        def recordedGraphml = ctx.manageBatchOutputs(appGraphmlTask, appXirFiles, appGraphDir, '.graphml',
                'carryAppXirToExport', exportDependencies)

        def appRdfTask = ctx.project.tasks.register('exportAppRDF', ctx.xsltTaskClass) { t ->
            t.group = 'lineage'
            t.description = 'Export per-processor RDF projections from app lineage artifacts.'
            t.dependsOn('carryAppXirToExport')
            ctx.setFileProperty(t, 'stylesheet', ctx.uniformAsset('exportLineageArtifacts', 'appRDF', '8.export/xsl/app-to-rdf.xsl'))
            t.source(appXirFiles)
            ctx.setFileProperty(t, 'outputDir', appRdfDir)
            t.outputExtension.set('.rdf')
            t.outputFormat.set('beautified')
            ctx.configureUniformSubtask(t, 'exportLineageArtifacts', 'appRDF')
        }
        def recordedRdf = ctx.manageBatchOutputs(appRdfTask, appXirFiles, appRdfDir, '.rdf',
                'carryAppXirToExport', exportDependencies)

        def appGraphmlFiles = ctx.project.files(appGraphDir).asFileTree.matching { include '*.graphml' }
        def appJsonTask = ctx.project.tasks.register('exportAppJson', ctx.pythonRunnerTaskClass) { t ->
            t.group = 'lineage'
            t.description = 'Export per-processor JSON projections from per-processor GraphML outputs.'
            t.dependsOn(recordedGraphml)
            t.inputs.files(appGraphmlFiles)
            configurePythonAssets(ctx, t, 'appJsonScript', '8.export/python/app_graphml_to_json.py')
            t.workDir = appJsonDir.get()
            t.args = [appGraphDir.get().absolutePath, appJsonDir.get().absolutePath] as String[]
            ctx.configureUniformSubtask(t, 'exportLineageArtifacts', 'appJson')
        }
        def recordedJson = ctx.manageBatchOutputs(appJsonTask, appGraphmlFiles, appJsonDir, '.json',
                recordedGraphml, exportDependencies)

        def exportReplacement = ctx.uniformReplacement('exportLineageArtifacts', exportDir, true, 'validateLineage')
        if (exportReplacement != null) {
            ctx.project.tasks.register('exportLineageArtifacts') {
                group = 'lineage'
                description = 'Lifecycle stage: export lineages and projections.'
                dependsOn(exportReplacement)
            }
        } else {
            ctx.project.tasks.register('exportLineageArtifacts') { t ->
                t.group = 'lineage'
                t.description = 'Lifecycle stage: export lineages and projections.'
                t.dependsOn(stageGraphml, stageRdf, 'exportJsonForGraph', 'addLayout')
                t.dependsOn('carryAppXirToExport', recordedGraphml, recordedRdf, recordedJson)
                ctx.configureUniformTask(t, 'exportLineageArtifacts')
            }
        }

        ctx.project.tasks.register('verifyPerProcessorExports') {
            group = 'lineage'
            description = 'Fail when generated per-processor export artifacts are missing.'
            dependsOn('exportLineageArtifacts')
            inputs.files(appXirFiles)
            doLast {
                def apps = appXirFiles.files.collect {
                    it.name.substring(0, it.name.length() - '.xir'.length())
                } as Set
                [graphml: appGraphDir, rdf: appRdfDir, json: appJsonDir].each { extension, directory ->
                    def missing = apps.findAll { !new File(directory.get(), "${it}.${extension}").isFile() }
                    if (!missing.isEmpty()) {
                        throw new GradleException("Missing per-processor ${extension} exports for ${missing.sort().join(', ')} under ${directory.get()}.")
                    }
                }
            }
        }
    }

    private static Object stageExport(def ctx, String taskName, String upstream, def source, def destination) {
        ctx.project.tasks.register(taskName, ctx.copyTaskClass) { t ->
            t.group = 'lineage'
            t.dependsOn(upstream)
            t.from(source)
            t.into(destination.map { it.parentFile })
            t.rename { destination.get().name }
            t.onlyIf { source.get().canonicalFile != destination.get().canonicalFile }
        }
    }

    private static void configurePythonAssets(def ctx, def task, String scriptKey, String defaultScript) {
        def script = ctx.fileProvider(ctx.uniformAsset('exportLineageArtifacts', scriptKey, defaultScript))
        def requirements = ctx.fileProvider(ctx.uniformAsset('exportLineageArtifacts', 'requirements', '8.export/python/requirements.txt'))
        task.script = script.get()
        task.requirements = requirements.get()
        task.inputs.file(script)
        task.inputs.file(requirements)
    }
}
