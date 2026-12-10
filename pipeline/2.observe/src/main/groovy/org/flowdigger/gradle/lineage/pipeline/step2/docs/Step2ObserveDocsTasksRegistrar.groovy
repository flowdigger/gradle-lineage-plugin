package org.flowdigger.gradle.lineage.pipeline.step2.docs

class Step2ObserveDocsTasksRegistrar {
    static List<String> register(def ctx) {
        def activeFiles = ctx.project.fileTree("${ctx.cfg.sourceRoot}/docs/active") {
            include '**/*.docx', '**/*.pptx', '**/*.xlsx'
            exclude '**/~$*'
        }
        def fdFiles = ctx.project.fileTree("${ctx.cfg.sourceRoot}/docs/fd") {
            include '**/*.docx', '**/*.pptx', '**/*.xlsx'
            exclude '**/~$*'
        }
        ctx.project.tasks.named('ooxmlToCanonical') {
            group = 'lineage'
            description = 'Observe OOXML documents under docs/active.'
            source(activeFiles)
            outputDirectory.set(ctx.project.file("${ctx.observeRoot}/ooxml/active"))
            targetExtension.set('.xml')
            legacyXmlOutput.set(true)
            onlyIf { !activeFiles.empty }
        }

        ctx.project.tasks.register('fdToCanonical', ctx.ooxmlTaskClass) {
            group = 'lineage'
            description = 'Observe functional-design OOXML documents under docs/fd.'
            source(fdFiles)
            outputDirectory.set(ctx.project.file("${ctx.observeRoot}/ooxml/fd"))
            targetExtension.set('.xir')
            legacyXmlOutput.set(true)
            onlyIf { !fdFiles.empty }
            ctx.configureXirOutput(delegate, null, null, false, 'OOXML can contain significant whitespace')
        }

        ctx.project.tasks.register("ooxmlTablesToXir", ctx.xsltTaskClass) {
            group = 'lineage'
            description = 'Translate canonical OOXML tables to XIR objects.'
            dependsOn('ooxmlToCanonical')
            ctx.setFileProperty(delegate, 'stylesheet', ctx.uniformAsset('extractLineageObservations', 'docTables',
                    '2.observe/xsl/docs/table2objects.xsl'))
            source(ctx.project.fileTree("${ctx.observeRoot}/ooxml/active") {
                include("**/*.xml")
            })
            outputDir.set(ctx.project.file("${ctx.observeRoot}/ooxml/fd"))
            outputExtension.set('.xir')
            outputFormat.convention('beautified')
            ctx.configureXirOutput(delegate, null, null, false, 'document table content has no proven whitespace policy')
        }

        ['ooxmlToCanonical', 'fdToCanonical', 'ooxmlTablesToXir']
    }
}
