package org.flowdigger.gradle.lineage.pipeline.step7

import org.gradle.api.GradleException

import javax.xml.XMLConstants
import javax.xml.stream.XMLInputFactory
import java.io.BufferedInputStream
import java.io.FileInputStream

class Step7ValidateLineageTasksRegistrar {
    static XMLInputFactory secureXmlInputFactory() {
        def factory = XMLInputFactory.newFactory()
        factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, false)
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false)
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, '')
        factory
    }

    static void register(def ctx) {
        def skipValidations = ctx.cfg.skipValidations as boolean
        def stitchedLineageFile = ctx.fileProvider(ctx.uniformOutputs.stitchLineage)
        def validationDir = ctx.fileProvider(ctx.uniformOutputs.validateLineage)
        ctx.project.tasks.register("carryAppXirToValidation", org.gradle.api.tasks.Sync) {
            group = 'lineage'
            description = 'Carry per-processor app lineage artifacts from stitch phase.'
            dependsOn("stitchLineage")
            from("${ctx.stitchRoot}/lineage/app/xir")
            into(validationDir.map { new File(it, 'lineage/app/xir') })
            include("**/*.xir")
        }

        ctx.project.tasks.register("validateStitchLinkReferences") {
            group = 'lineage'
            description = 'Validate stitch-link direct-flow references with streaming XML scan.'
            dependsOn("stitchLineage")
            inputs.file(stitchedLineageFile)
            outputs.file(validationDir.map { new File(it, 'stitch-link-reference-validation.marker') })
            onlyIf { !skipValidations }
            doLast {
                def input = stitchedLineageFile.get()
                if (!input.exists()) {
                    throw new GradleException("Missing stitched lineage input for stitch-link validation: ${input}")
                }

                def xmlInputFactory = Step7ValidateLineageTasksRegistrar.secureXmlInputFactory()

                def directFlowIds = new HashSet<String>(131072)
                def declarationIds = new HashSet<String>()
                def collectReader = xmlInputFactory.createXMLStreamReader(new BufferedInputStream(new FileInputStream(input)))
                try {
                    while (collectReader.hasNext()) {
                        if (collectReader.next() == javax.xml.stream.XMLStreamConstants.START_ELEMENT) {
                            if (collectReader.localName == 'stitched-flow') {
                                def directFlowId = collectReader.getAttributeValue(null, 'direct-flow-id')
                                if (directFlowId != null && !directFlowId.isBlank()) directFlowIds.add(directFlowId)
                            } else if (collectReader.localName == 'declared-link') {
                                def declarationId = collectReader.getAttributeValue(null, 'id')
                                if (declarationId != null && !declarationId.isBlank()) declarationIds.add(declarationId)
                            }
                        }
                    }
                } finally {
                    collectReader.close()
                }

                def missingFrom = 0
                def missingTo = 0
                def missingDeclarations = 0
                def missingFromSamples = []
                def missingToSamples = []
                def missingDeclarationSamples = []
                def sampleLimit = 5

                def validateReader = xmlInputFactory.createXMLStreamReader(new BufferedInputStream(new FileInputStream(input)))
                try {
                    while (validateReader.hasNext()) {
                        if (validateReader.next() != javax.xml.stream.XMLStreamConstants.START_ELEMENT || validateReader.localName != 'stitch-link') {
                            continue
                        }

                        def fromDirectFlowId = validateReader.getAttributeValue(null, 'from-direct-flow-id')
                        if (fromDirectFlowId == null || fromDirectFlowId.isBlank() || !directFlowIds.contains(fromDirectFlowId)) {
                            missingFrom++
                            if (missingFromSamples.size() < sampleLimit) {
                                missingFromSamples << (fromDirectFlowId ?: '<missing>')
                            }
                        }

                        def toDirectFlowId = validateReader.getAttributeValue(null, 'to-direct-flow-id')
                        if (toDirectFlowId == null || toDirectFlowId.isBlank() || !directFlowIds.contains(toDirectFlowId)) {
                            missingTo++
                            if (missingToSamples.size() < sampleLimit) {
                                missingToSamples << (toDirectFlowId ?: '<missing>')
                            }
                        }
                        def declarationId = validateReader.getAttributeValue(null, 'declaration-id')
                        def declared = validateReader.getAttributeValue(null, 'evidence-kind') == 'declared-distribution'
                        if ((declared || declarationId != null) &&
                                (declarationId == null || declarationId.isBlank() || !declarationIds.contains(declarationId))) {
                            missingDeclarations++
                            if (missingDeclarationSamples.size() < sampleLimit) missingDeclarationSamples << (declarationId ?: '<missing>')
                        }
                    }
                } finally {
                    validateReader.close()
                }

                if (missingFrom > 0 || missingTo > 0 || missingDeclarations > 0) {
                    throw new GradleException(
                            "stitch-link direct-flow reference validation failed: " +
                                    "missing from-direct-flow-id=${missingFrom} samples=${missingFromSamples}; " +
                                    "missing to-direct-flow-id=${missingTo} samples=${missingToSamples}; " +
                                    "missing declaration-id=${missingDeclarations} samples=${missingDeclarationSamples}"
                    )
                }

                def markerFile = new File(validationDir.get(), 'stitch-link-reference-validation.marker')
                markerFile.parentFile.mkdirs()
                markerFile.text = "ok\n"
            }
        }

        def replacement = ctx.uniformReplacement('validateLineage', validationDir, true, 'stitchLineage')
        if (replacement != null) {
            ctx.project.tasks.register('validateLineage') {
                group = 'lineage'
                description = 'Lifecycle stage: validateLineage'
                dependsOn(replacement)
            }
        } else {
            ctx.project.tasks.register("validateLineage", ctx.schematronTaskClass) {
                group = 'lineage'
                description = 'Lifecycle stage: validateLineage'
                dependsOn("stitchLineage", "validateStitchLinkReferences")
                ctx.setFileProperty(delegate, 'schema', ctx.uniformAsset('validateLineage', 'schema',
                        '7.validate-lineage/schematron/validate-lineage.sch'))
                source stitchedLineageFile
                ctx.setFileProperty(delegate, 'outputDir', validationDir)
                failOnError.set(true)
                expandText.set(true)
                workers.set(4)
                ctx.configureUniformTask(delegate, 'validateLineage')
                onlyIf { !skipValidations }
                doFirst {
                    logger.lifecycle("Running stitched-lineage Schematron validation (skipLineageValidations=${skipValidations}).")
                }
            }
        }
    }
}
