package org.flowdigger.gradle.lineage.pipeline.step2

import org.gradle.api.GradleException
import org.flowdigger.gradle.lineage.pipeline.step2.config.Step2ObserveConfigurationTasksRegistrar
import org.flowdigger.gradle.lineage.pipeline.step2.docs.Step2ObserveDocsTasksRegistrar
import org.flowdigger.gradle.lineage.pipeline.step2.java.Step2ObserveJavaTasksRegistrar
import org.flowdigger.gradle.lineage.pipeline.step2.sql.Step2ObserveSqlTasksRegistrar

class Step2ObserveTasksRegistrar {
    static void register(def ctx) {
        def sqlObserveTasks = Step2ObserveSqlTasksRegistrar.register(ctx)
        def javaObserveTasks = Step2ObserveJavaTasksRegistrar.register(ctx)
        def configurationTask = Step2ObserveConfigurationTasksRegistrar.register(ctx)
        def docsObserveTasks = Step2ObserveDocsTasksRegistrar.register(ctx)
        def customObserveTasks = ctx.cfg.sourceSets.findAll { it.parserKind == 'custom' }.collect { sourceSet ->
            def outputDirectory = ctx.sourceOutputDirectory(sourceSet, 'extractLineageObservations',
                    "${ctx.observeRoot}/custom/${sourceSet.key}")
            def task = ctx.sourceReplacement(sourceSet, 'extractLineageObservations', outputDirectory,
                    sourceSet.stageTasks.parseLineageSources)
            if (task == null) {
                throw new GradleException("Custom profile '${sourceSet.profile}' must replace extractLineageObservations for sourceSet '${sourceSet.name}'.")
            }
            sourceSet.stageOutputs.extractLineageObservations = outputDirectory
            sourceSet.stageTasks.extractLineageObservations = task
            task
        }

        ctx.project.tasks.register("extractLineageObservations") {
            group = 'lineage'
            description = 'Lifecycle stage: extractLineageObservations'
            dependsOn("parseLineageSources")
            dependsOn(sqlObserveTasks)
            dependsOn(javaObserveTasks)
            dependsOn(configurationTask)
            dependsOn(docsObserveTasks)
            dependsOn(customObserveTasks)
        }
    }
}
