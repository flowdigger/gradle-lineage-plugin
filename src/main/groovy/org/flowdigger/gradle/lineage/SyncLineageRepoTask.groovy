package org.flowdigger.gradle.lineage

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault

import javax.inject.Inject

@DisableCachingByDefault(because = 'Repository synchronization checks remote state on each run.')
abstract class SyncLineageRepoTask extends DefaultTask {
    @Input
    abstract Property<String> getRepoName()

    @Input
    abstract Property<String> getRepoUri()

    @Input
    abstract Property<String> getRepoRef()

    @Input
    abstract Property<String> getRefSource()

    @Internal
    abstract DirectoryProperty getCheckoutDirectory()

    @Inject
    abstract ExecOperations getExecOperations()

    @TaskAction
    void sync() {
        def directory = checkoutDirectory.get().asFile
        def ref = repoRef.get()
        logger.lifecycle("Lineage repo ${repoName.get()}: using ref '${ref}' (${refSource.get()}).")
        if (!directory.exists()) {
            if (!directory.parentFile.isDirectory() && !directory.parentFile.mkdirs()) {
                throw new GradleException("Cannot create lineage source directory ${directory.parentFile}.")
            }
            execOperations.exec {
                commandLine('git', 'clone', '--branch', ref, '--', repoUri.get(), directory.absolutePath)
            }.assertNormalExitValue()
        } else {
            if (!directory.isDirectory()) {
                throw new GradleException("Lineage checkout is not a directory: ${directory}.")
            }
            execOperations.exec {
                commandLine('git', '-C', directory.absolutePath, 'fetch', '--all', '--prune')
            }.assertNormalExitValue()
            execOperations.exec {
                commandLine('git', '-C', directory.absolutePath, 'checkout', ref)
            }.assertNormalExitValue()
            execOperations.exec {
                commandLine('git', '-C', directory.absolutePath, 'pull', '--ff-only', 'origin', ref)
            }.assertNormalExitValue()
        }
    }
}
