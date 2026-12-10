package org.flowdigger.gradle.lineage.pipeline.step6

import groovy.xml.MarkupBuilder
import org.gradle.api.GradleException

import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class Step6StitchTasksRegistrar {
    static DocumentBuilderFactory secureDocumentBuilderFactory() {
        def factory = DocumentBuilderFactory.newInstance()
        factory.setNamespaceAware(false)
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        factory.setFeature('http://apache.org/xml/features/disallow-doctype-decl', true)
        factory.setFeature('http://xml.org/sax/features/external-general-entities', false)
        factory.setFeature('http://xml.org/sax/features/external-parameter-entities', false)
        factory.setXIncludeAware(false)
        factory.setExpandEntityReferences(false)
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, '')
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, '')
        factory
    }

    static void register(def ctx) {
        def sqlEnabled = ctx.cfg.sqlEnabled as boolean
        def javaEnabled = ctx.cfg.javaEnabled as boolean
        def skipValidations = ctx.cfg.skipValidations as boolean
        def verifyVre = ctx.cfg.verifyVreJavaLineageCoverage as boolean
        def failOnZeroOperationalFlow = ctx.parseBool(ctx.project.findProperty('lineageFailOnZeroOperationalFlow')
                ?: ctx.project.providers.environmentVariable('LINEAGE_FAIL_ON_ZERO_OPERATIONAL_FLOW').orNull
                ?: 'false')
        def cleanRequested = ctx.cleanRequested
        def stitchStage = ctx.cfg.uniformStages.stitchLineage
        def appSticherStylesheet = stitchStage?.assets?.containsKey('generateApps') ?
                stitchStage.assets.generateApps : (ctx.cfg.appSticherStylesheet ?: ctx.asset('6.stitch/xsl/call-app.xsl'))
        def architectureModelFile = ctx.cfg.architectureModelFile.toString()
        def architectureProcessedFile = ctx.cfg.architectureProcessedFile.toString()
        def architectureInput = architectureModelFile
        def architectureTask = null
        if (ctx.cfg.architectureInputFormat == 'archimate-exchange') {
            architectureInput = "${ctx.stitchRoot}/architecture-conversion/model.xml"
            if (ctx.project.file(architectureInput) == ctx.project.file(architectureProcessedFile)) {
                throw new GradleException('Converted architecture input and processed architecture output must differ.')
            }
            def conversionStylesheet = ctx.cfg.architecture.stylesheet.get() ?: ctx.asset('6.stitch/xsl/archi2model.xsl')
            def convertedInput = architectureInput
            architectureTask = ctx.project.tasks.register('convertArchitectureModel', ctx.xsltTaskClass) { t ->
                t.group = 'lineage'
                t.description = 'Convert ArchiMate Open Exchange XML into a layout-free architecture model.'
                t.dependsOn(ctx.cfg.architecture.dependencies)
                ctx.setFileProperty(t, 'stylesheet', conversionStylesheet)
                ctx.setFileProperty(t, 'inputFile', architectureModelFile)
                ctx.setFileProperty(t, 'outputFile', convertedInput)
                t.outputFormat.set('beautified')
            }
        } else if (ctx.cfg.architecture.stylesheet.get() != null) {
            throw new GradleException("architecture.stylesheet requires inputFormat 'archimate-exchange'.")
        }
        def configurationDir = ctx.project.file("${ctx.stitchRoot}/configuration")
        def appXmlDir = ctx.project.file("${ctx.stitchRoot}/lineage/app/xml")
        def indexDir = ctx.project.file("${ctx.stitchRoot}/lineage")
        def mergedFlows = ctx.project.file("${ctx.mergeRoot}/direct-flows.merged.xml")
        def javaSourceMap = ctx.project.file("${ctx.stitchRoot}/java-sources.xml")
        def sqlIndexRoot = ctx.project.file(ctx.sqlIndexRoot)
        def stitcher = ctx.fileProvider(appSticherStylesheet)
        def javaSources = ctx.javaSourceSets.collect { sourceSet ->
            [key: sourceSet.key.toString(), directory: ctx.fileProvider(sourceSet.stageOutputs.deriveDirectFlows)]
        }
        def writeJavaSources = ctx.project.tasks.register('writeJavaSourceConfiguration') { t ->
            t.group = 'lineage'
            t.dependsOn('deriveDirectFlows')
            t.inputs.property('domains', javaSources.collect { it.key })
            javaSources.each { t.inputs.files(it.directory) }
            t.outputs.file(javaSourceMap)
            t.doLast {
                javaSourceMap.parentFile.mkdirs()
                javaSourceMap.withWriter('UTF-8') { writer ->
                    def xml = new MarkupBuilder(writer)
                    xml.sources {
                        javaSources.each { entry ->
                            def uri = entry.directory.get().toURI().toString()
                            source(domain: entry.key, uri: uri.endsWith('/') ? uri : uri + '/')
                        }
                    }
                }
            }
        }
        def stageConfiguration = ctx.project.tasks.register('stageStitchConfiguration', org.gradle.api.tasks.Sync) {
            group = 'lineage'
            dependsOn('extractLineageObservations')
            from("${ctx.observeRoot}/configuration")
            into(configurationDir)
        }
        ctx.project.tasks.register("stageStitchInputs") {
            group = 'lineage'
            description = 'Stage configuration and observed lineage assets for call-app stitching.'
            dependsOn(stageConfiguration, writeJavaSources, "mergeDirectFlows", "buildSqlIndicesForStitch")
            doLast {
                configurationDir.mkdirs()
                indexDir.mkdirs()
                Step6StitchTasksRegistrar.indexFiles(indexDir).each { file ->
                    if (!file.delete()) throw new GradleException("Cannot replace staged SQL index ${file}.")
                }
                if (sqlEnabled) {
                    Step6StitchTasksRegistrar.indexFiles(sqlIndexRoot).each { file ->
                        Files.copy(file.toPath(), new File(indexDir, file.name).toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                }
            }
        }

        ctx.project.tasks.register("verifyCallAppSqlInputs") {
            group = 'lineage'
            description = 'Fail fast when required SQL and Java resources for call-app are missing.'
            dependsOn("stageStitchInputs")
            doLast {
                if (sqlEnabled) {
                    def available = Step6StitchTasksRegistrar.indexFiles(indexDir).collect { it.name }
                    def schemas = available.collect {
                        it.replaceFirst(/^(call-tree|procedure|table-index)\./, '').replaceFirst(/\.(xml|xir)$/, '')
                    }.unique()
                    schemas.each { schema ->
                        ['call-tree', 'procedure', 'table-index'].each { prefix ->
                            if (!available.any { it == "${prefix}.${schema}.xml" || it == "${prefix}.${schema}.xir" }) {
                                throw new GradleException("Missing SQL index resource ${prefix}.${schema}.{xml,xir} under ${indexDir}")
                            }
                        }
                    }
                }

                if (javaEnabled) {
                    javaSources.each { source ->
                        def domain = source.key
                        def javaDirectFlowFile = new File(source.directory.get(), "direct-flow.${domain}.xml")
                        if (!javaDirectFlowFile.exists()) {
                            throw new GradleException("Missing Java direct-flow resource for call-app: ${javaDirectFlowFile}. Run deriveDirectFlows before stitch generation.")
                        }
                    }
                }
            }
        }

        def modelInput = architectureInput
        ctx.project.tasks.register('generateApps', ctx.xsltTaskClass) { t ->
            t.group = 'lineage'
            t.description = 'Generate stitched application artifacts using architecture + configuration glue.'
            t.dependsOn("verifyCallAppSqlInputs")
            t.dependsOn(ctx.cfg.architecture.dependencies)
            if (architectureTask != null) t.dependsOn(architectureTask)
            t.inputs.file(mergedFlows)
            t.inputs.file(javaSourceMap)
            ctx.trackCollectionInput(t, configurationDir, '**/*.xml')
            ctx.trackCollectionInput(t, indexDir, '*.xml')
            ctx.trackCollectionInput(t, indexDir, '*.xir')
            t.outputs.dir(appXmlDir)
            t.doFirst {
                def stylesheet = stitcher.get()
                if (!stylesheet.exists()) {
                    throw new GradleException("App stitcher stylesheet not found: ${stylesheet}")
                }
                appXmlDir.mkdirs()
                Step6StitchTasksRegistrar.xmlFiles(appXmlDir).each { file ->
                    if (!file.delete()) throw new GradleException("Cannot replace generated app ${file}.")
                }
            }
            ctx.setFileProperty(t, 'inputFile', modelInput)
            ctx.setFileProperty(t, 'stylesheet', appSticherStylesheet)
            ctx.setFileProperty(t, 'outputFile', architectureProcessedFile)
            t.param 'work-uri', ctx.project.file(ctx.stitchRoot).toURI().toString()
            t.param 'configuration-uri', ctx.toCollectionUri(configurationDir.toString(), '*.xml')
            t.param 'direct-flows-uri', mergedFlows.toURI().toString()
            t.param 'java-source-map-uri', javaSourceMap.toURI().toString()
            ctx.configureUniformSubtask(t, 'stitchLineage', 'generateApps')
        }

        def appXirDir = ctx.project.file("${ctx.stitchRoot}/lineage/app/xir")
        def appXmlFiles = ctx.project.fileTree(appXmlDir) { include '**/*.xml' }
        def postProcess = ctx.project.tasks.register('postProcessApps', ctx.xsltTaskClass) { t ->
            t.group = 'lineage'
            t.description = 'Convert generated stitched application XML artifacts to XIR.'
            t.dependsOn('generateApps')
            ctx.setFileProperty(t, 'stylesheet', ctx.uniformAsset('stitchLineage', 'postProcessApps', '6.stitch/xsl/identity.xsl'))
            t.source(appXmlFiles)
            t.outputExtension.set('.xir')
            t.outputFormat.convention('beautified')
            ctx.setFileProperty(t, 'outputDir', appXirDir)
            ctx.configureUniformSubtask(t, 'stitchLineage', 'postProcessApps')
            ctx.configureXirOutput(t, ctx.cfg.uniformStages.stitchLineage, 'postProcessApps', false,
                    'stitched application content can contain significant whitespace')
        }
        def recordedApps = ctx.manageBatchOutputs(postProcess, appXmlFiles, appXirDir, '.xir',
                'generateApps', stitchStage?.dependencies ?: [])

        ctx.project.tasks.register("verifyVreJavaLineageCoverage") {
            group = 'lineage'
            description = 'Fail fast when VRE Java lineage coverage for DSA is missing in batch app outputs.'
            dependsOn(recordedApps)
            onlyIf { !skipValidations && javaEnabled && verifyVre }
            doLast {
                ['buss.vre.batch.xml', 'cons.vre.batch.xml'].each { appFileName ->
                    def appFile = new File(appXmlDir, appFileName)
                    if (!appFile.exists()) {
                        throw new GradleException("Missing stitched app artifact for coverage validation: ${appFile}")
                    }

                    def factory = Step6StitchTasksRegistrar.secureDocumentBuilderFactory()
                    def appDoc = factory.newDocumentBuilder().parse(appFile)
                    def xpath = javax.xml.xpath.XPathFactory.newInstance().newXPath()
                    def dsaJavaLineageCount = xpath.evaluate("count(/applicationcomponent/database[@name='dsa']/java-lineage)", appDoc) as Double
                    if (dsaJavaLineageCount < 1d) {
                        throw new GradleException("Missing DSA java-lineage section in ${appFileName}. Add <database name=\"dsa\"><java-lineage .../></database> for VRE coverage.")
                    }

                    def operationalRoleCount = xpath.evaluate("count(/applicationcomponent/database[@name='dsa']/java-lineage/role[@name='operational' and @schema='dsa'])", appDoc) as Double
                    if (operationalRoleCount < 1d) {
                        throw new GradleException("Missing DSA operational role in ${appFileName} java-lineage.")
                    }

                    def totalOperationalFlowCount = xpath.evaluate("sum(/applicationcomponent/database/java-lineage/role[@name='operational']/@flow-count)", appDoc) as Double
                    if (totalOperationalFlowCount.isNaN() || totalOperationalFlowCount <= 0) {
                        def msg = "No operational java-lineage flows found in ${appFileName}. Check class-prefix selectors and Java direct-flow inputs."
                        if (failOnZeroOperationalFlow) {
                            throw new GradleException(msg)
                        }
                        logger.lifecycle("WARN: ${msg} Continuing because strict zero-flow enforcement is disabled. Enable with -PlineageFailOnZeroOperationalFlow=true or LINEAGE_FAIL_ON_ZERO_OPERATIONAL_FLOW=true.")
                    }
                }
            }
        }

        def stitchedOutput = ctx.uniformOutputs.stitchLineage
        def replacement = ctx.uniformReplacement('stitchLineage', stitchedOutput, false, 'mergeDirectFlows')
        if (replacement != null) {
            ctx.project.tasks.register('stitchLineage') {
                group = 'lineage'
                description = 'Lifecycle stage: stitchLineage'
                dependsOn(replacement)
            }
        } else {
            ctx.project.tasks.register("stitchLineage", ctx.xsltTaskClass) {
                group = 'lineage'
                description = 'Lifecycle stage: stitchLineage'
                dependsOn("mergeDirectFlows", "verifyVreJavaLineageCoverage")
                ctx.setFileProperty(delegate, 'stylesheet', ctx.uniformAsset('stitchLineage', 'stitchLineage', '6.stitch/xsl/stitch-lineage.xsl'))
                ctx.setFileProperty(delegate, 'inputFile', mergedFlows)
                ctx.setFileProperty(delegate, 'outputFile', stitchedOutput)
                outputExtension.set('.xml')
                outputFormat.set('beautified')
                param('table-index-uri', ctx.toCollectionUri(indexDir.toString(), 'table-index.*'))
                param('configuration-uri', ctx.toCollectionUri(configurationDir.toString(), '*.xml'))
                param('application-uri', ctx.toCollectionUri(appXmlDir.toString(), '*.xml'))
                ctx.trackCollectionInput(delegate, indexDir, 'table-index.*')
                ctx.trackCollectionInput(delegate, configurationDir, '**/*.xml')
                ctx.trackCollectionInput(delegate, appXmlDir, '**/*.xml')
                ctx.configureUniformTask(delegate, 'stitchLineage')
                outputs.upToDateWhen { !cleanRequested }
            }
        }
    }

    static List<File> indexFiles(File directory) {
        (directory.listFiles() ?: []).findAll { file ->
            file.isFile() && file.name ==~ /(call-tree|procedure|table-index)\..+\.(xml|xir)/
        }
    }

    static List<File> xmlFiles(File directory) {
        if (!directory.isDirectory()) return []
        def files = []
        Files.walk(directory.toPath()).withCloseable { paths ->
            paths.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith('.xml') }
                    .forEach { files << it.toFile() }
        }
        files
    }
}
