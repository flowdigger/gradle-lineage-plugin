package org.flowdigger.gradle.lineage

import groovy.json.JsonOutput
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertThrows
import static org.junit.jupiter.api.Assertions.assertTrue

class ManagedLineageOutputsTaskTest {
    @TempDir
    File tempDir

    @Test
    void "leaves pre-manifest outputs untouched and prunes recorded files"() {
        def task = task()
        def inputs = new File(tempDir, 'inputs')
        def outputs = new File(tempDir, 'outputs')
        inputs.mkdirs()
        outputs.mkdirs()
        def source = new File(inputs, 'current.sql')
        source.text = 'source'
        def managed = new File(outputs, 'current.xml')
        managed.text = 'generated'
        def legacy = new File(outputs, 'legacy.xml')
        legacy.text = 'unowned'

        task.record.set(false)
        task.reconcile()
        assertTrue(legacy.isFile())
        task.record.set(true)
        task.reconcile()
        assertTrue(source.delete())
        task.record.set(false)
        task.reconcile()
        assertFalse(managed.exists())
        assertTrue(legacy.isFile())
    }

    @Test
    void "rejects manifest paths outside the managed directory"() {
        def task = task()
        def outputs = new File(tempDir, 'outputs')
        outputs.mkdirs()
        def outside = new File(tempDir, 'outside.xml')
        outside.text = 'keep'
        def manifest = task.manifestFile.get().asFile
        manifest.parentFile.mkdirs()
        manifest.text = JsonOutput.toJson([directory: outputs.canonicalPath, files: ['../outside.xml']])
        task.record.set(false)

        def error = assertThrows(GradleException) { task.reconcile() }
        assertTrue(error.message.contains('Invalid managed lineage output path'))
        assertTrue(outside.isFile())
    }

    @Test
    void "rejects multiple inputs mapping to the same output"() {
        def task = task()
        def inputs = new File(tempDir, 'inputs')
        inputs.mkdirs()
        new File(inputs, 'same.sql').text = 'sql'
        new File(inputs, 'same.pks').text = 'pks'
        task.record.set(false)

        def error = assertThrows(GradleException) { task.reconcile() }
        assertTrue(error.message.contains('Multiple lineage inputs map to'))
    }

    @Test
    void "clears only parser outputs scheduled for conversion"() {
        def project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        def inputs = new File(tempDir, 'inputs')
        def outputs = new File(tempDir, 'outputs')
        inputs.mkdirs()
        outputs.mkdirs()
        def fresh = new File(inputs, 'fresh.sql')
        def changed = new File(inputs, 'changed.sql')
        def freshOutput = new File(outputs, 'fresh.xml')
        def changedOutput = new File(outputs, 'changed.xml')
        [fresh, changed, freshOutput, changedOutput].each { it.text = 'content' }
        def time = System.currentTimeMillis() - 30000
        assertTrue(fresh.setLastModified(time - 5000))
        assertTrue(changed.setLastModified(time + 5000))
        assertTrue(freshOutput.setLastModified(time))
        assertTrue(changedOutput.setLastModified(time))

        ManagedLineageOutputsTask.clearParserOutputs(project.fileTree(inputs), outputs, '.xml', false)
        assertTrue(freshOutput.isFile())
        assertFalse(changedOutput.exists())
        ManagedLineageOutputsTask.clearParserOutputs(project.fileTree(inputs), outputs, '.xml', true)
        assertFalse(freshOutput.exists())
    }

    @Test
    void "does not delete source files when parser input and output overlap"() {
        def project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        def input = new File(tempDir, 'source.xml')
        input.text = 'keep'

        def error = assertThrows(GradleException) {
            ManagedLineageOutputsTask.clearParserOutputs(project.fileTree(tempDir), tempDir, '.xml', true)
        }
        assertTrue(error.message.contains('cannot overwrite its input'))
        assertTrue(input.isFile())
    }

    private ManagedLineageOutputsTask task() {
        def project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        def task = project.tasks.create('managed', ManagedLineageOutputsTask)
        task.inputFiles.from(project.fileTree(new File(tempDir, 'inputs')))
        task.managedDirectory.set(new File(tempDir, 'outputs'))
        task.manifestFile.set(new File(tempDir, 'manifests/managed.json'))
        task.outputExtension.set('.xml')
        task
    }
}
