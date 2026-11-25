package org.flowdigger.gradle.lineage.pipeline.step9

import org.gradle.api.GradleException
import org.gradle.api.tasks.Sync

class Step9PublishTasksRegistrar {
    static void register(def ctx) {
        def exportDir = ctx.fileProvider(ctx.uniformOutputs.exportLineageArtifacts)
        def publishDir = ctx.fileProvider(ctx.uniformOutputs.publishLineage)
        def replacement = ctx.uniformReplacement('publishLineage', publishDir, true, 'exportLineageArtifacts')
        if (replacement != null) {
            ctx.project.tasks.register('publishLineage') {
                group = 'lineage'
                description = 'Lifecycle stage: publishLineage'
                dependsOn(replacement)
            }
        } else {
            ctx.project.tasks.register('publishLineage', Sync) { t ->
                t.group = 'lineage'
                t.description = 'Lifecycle stage: publishLineage'
                t.dependsOn('exportLineageArtifacts')
                if (ctx.cfg.uniformStages.exportLineageArtifacts?.replacementTask == null) {
                    t.dependsOn('verifyPerProcessorExports')
                }
                t.from(exportDir)
                t.into(publishDir)
                t.exclude('**/.venv/**', '**/__pycache__/**', '**/*.pyc')
                t.doFirst {
                    def source = exportDir.get().canonicalFile.toPath()
                    def destination = publishDir.get().canonicalFile.toPath()
                    if (source.startsWith(destination) || destination.startsWith(source)) {
                        throw new GradleException("Lineage export and publish directories must not overlap: ${source}, ${destination}.")
                    }
                }
                ctx.configureUniformTask(t, 'publishLineage')
            }
        }
    }
}
