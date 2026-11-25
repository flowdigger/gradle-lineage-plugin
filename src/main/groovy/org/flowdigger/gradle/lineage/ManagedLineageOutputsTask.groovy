package org.flowdigger.gradle.lineage

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileTree
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

@DisableCachingByDefault(because = 'Managed output reconciliation must run even for empty sources.')
abstract class ManagedLineageOutputsTask extends DefaultTask {
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    abstract ConfigurableFileCollection getInputFiles()

    @Internal
    abstract DirectoryProperty getManagedDirectory()

    @Internal
    abstract RegularFileProperty getManifestFile()

    @Input
    abstract Property<String> getOutputExtension()

    @Input
    abstract Property<Boolean> getRecord()

    @TaskAction
    void reconcile() {
        def root = managedDirectory.get().asFile.canonicalFile
        def manifest = manifestFile.get().asFile
        def expected = expectedOutputs(inputFiles.asFileTree, root, outputExtension.get())

        if (record.get()) {
            writeManifest(root, manifest, expected)
            return
        }
        if (!manifest.isFile()) return

        def previous
        try {
            previous = new JsonSlurper().parse(manifest, 'UTF-8')
        } catch (Exception ex) {
            throw new GradleException("Cannot read lineage output manifest ${manifest}.", ex)
        }
        if (!(previous instanceof Map) || !(previous.directory instanceof String) || !(previous.files instanceof List) ||
                previous.files.any { !(it instanceof String) }) {
            throw new GradleException("Invalid lineage output manifest ${manifest}.")
        }
        if (previous.directory != root.path) {
            logger.warn("Lineage output directory changed from {} to {}; old outputs were left untouched.",
                    previous.directory, root)
            return
        }
        previous.files.findAll { !expected.contains(it) }.each { relative ->
            def file = ManagedLineageOutputsTask.checkedOutput(root, relative as String)
            if (file.exists() && (!file.isFile() || !file.delete())) {
                throw new GradleException("Cannot remove stale lineage output ${file}.")
            }
        }
    }

    static void recordOutputs(FileTree inputs, File directory, File manifest, String extension) {
        def root = directory.canonicalFile
        writeManifest(root, manifest, expectedOutputs(inputs, root, extension))
    }

    static void clearParserOutputs(FileTree inputs, File directory, String extension, boolean force) {
        def root = directory.canonicalFile
        expectedOutputs(inputs, root, extension)
        inputs.visit { details ->
            if (!details.directory) {
                def output = ManagedLineageOutputsTask.checkedOutput(root,
                        outputPath(details.relativePath.pathString, extension))
                if (details.file.canonicalFile == output) {
                    throw new GradleException("Parser output ${output} cannot overwrite its input.")
                }
                if (output.exists() && (force || details.file.lastModified() >= output.lastModified() || output.length() == 0)) {
                    if (!output.isFile() || !output.delete()) {
                        throw new GradleException("Cannot replace parser output ${output}.")
                    }
                }
            }
        }
    }

    private static Set<String> expectedOutputs(FileTree inputs, File root, String extension) {
        def expected = new LinkedHashSet<String>()
        inputs.visit { details ->
            if (!details.directory) {
                def target = outputPath(details.relativePath.pathString, extension)
                ManagedLineageOutputsTask.checkedOutput(root, target)
                if (!expected.add(target)) {
                    throw new GradleException("Multiple lineage inputs map to ${new File(root, target)}.")
                }
            }
        }
        expected
    }

    private static String outputPath(String relative, String extension) {
        def dot = relative.lastIndexOf('.')
        extension.isEmpty() ? relative : (dot > 0 ? relative.substring(0, dot) : relative) + extension
    }

    private static void writeManifest(File root, File manifest, Set<String> expected) {
        def managed = expected.findAll { ManagedLineageOutputsTask.checkedOutput(root, it).isFile() }.sort()
        if (!manifest.parentFile.isDirectory() && !manifest.parentFile.mkdirs()) {
            throw new GradleException("Cannot create lineage output manifest directory ${manifest.parentFile}.")
        }
        manifest.setText(JsonOutput.toJson([directory: root.path, files: managed]), 'UTF-8')
    }

    static File checkedOutput(File root, String relative) {
        def path = new File(relative)
        def output = new File(root, relative).canonicalFile
        if (path.isAbsolute() || output == root || !output.toPath().startsWith(root.toPath())) {
            throw new GradleException("Invalid managed lineage output path '${relative}' under ${root}.")
        }
        output
    }
}
