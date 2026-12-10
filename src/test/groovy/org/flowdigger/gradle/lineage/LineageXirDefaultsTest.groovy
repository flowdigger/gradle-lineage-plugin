package org.flowdigger.gradle.lineage

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.*

class LineageXirDefaultsTest {
    abstract static class OutputTask extends DefaultTask {
        @Input abstract Property<String> getOutputFormat()
        @Input abstract Property<String> getOutputExtension()
        @Input abstract Property<Boolean> getXirStructuralIndentation()
    }

    @Test
    void "defaults accept providers and keep asset access"() {
        def project = ProjectBuilder.builder().build()
        def ext = new LineagePipelineExtension(defaults: new LineageDefaults(project))
        assertFalse(ext.defaults.xirOutputFormat.present)
        ext.defaults { xirOutputFormat.set(project.provider { 'beautified' }) }
        assertEquals('beautified', ext.defaults.xirOutputFormat.get())
        assertNotNull(ext.defaults.file('2.observe/xsl/sql/extract.xsl'))
    }

    @Test
    void "parser aliases merge by scope and reject same scope ambiguity"() {
        [true, false].each { legacyProfile ->
            def profile = new LineageStage('parseLineageSources')
            def source = new LineageStage('parseLineageSources')
            if (legacyProfile) {
                profile.parameter('outputFormat', 'compact')
                source.taskProperty('outputFormat', 'beautified')
            } else {
                profile.taskProperty('outputFormat', 'compact')
                source.parameter('outputFormat', 'beautified')
            }
            def merged = LineageStage.combine(profile.name, profile, source)
            assertEquals('beautified', merged.taskProperties.outputFormat)
            assertFalse(merged.parameters.containsKey('outputFormat'))
        }
        def stage = new LineageStage('parseLineageSources')
        stage.parameter('outputFormat', 'compact')
        stage.taskProperty('outputFormat', 'beautified')
        assertThrows(GradleException) { stage.effectiveTaskProperties() }
    }

    @Test
    void "source primary format wins over profile qualified format"() {
        def profile = new LineageStage('extractLineageObservations')
        profile.taskProperty('normalizeDomain::outputFormat', 'compact')
        def source = new LineageStage(profile.name)
        source.taskProperty('outputFormat', 'beautified')
        def merged = LineageStage.combine(profile.name, profile, source)
        assertEquals([outputFormat: 'beautified'], merged.taskProperties)
    }

    @Test
    void "format conventions are XIR only and can be overridden on task"() {
        def project = ProjectBuilder.builder().build()
        def ext = new LineagePipelineExtension(defaults: new LineageDefaults(project))
        def context = new LineagePipelineContext(project: project, ext: ext)
        ext.defaults.xirOutputFormat.set('compact')
        ['.xir', '.xml', '.json'].eachWithIndex { suffix, index ->
            def task = project.tasks.create("output${index}", OutputTask)
            task.outputExtension.set(suffix)
            task.outputFormat.convention('beautified')
            context.configureXirOutput(task, null, null, true, '')
            assertEquals(suffix == '.xir' ? 'compact' : 'beautified', task.outputFormat.get())
            task.outputFormat.set('beautified')
            assertEquals('beautified', task.outputFormat.get())
        }
        def xml = project.tasks.create('explicitXml', OutputTask)
        xml.outputExtension.set('.xml')
        xml.outputFormat.convention('beautified')
        def stage = new LineageStage('parseLineageSources')
        stage.parameter('outputFormat', 'compact')
        context.configureXirOutput(xml, stage, null, true, '')
        assertEquals('compact', xml.outputFormat.get())
    }

    @Test
    void "unsafe output falls back and unset default preserves old conventions"() {
        def project = ProjectBuilder.builder().build()
        def ext = new LineagePipelineExtension(defaults: new LineageDefaults(project))
        def context = new LineagePipelineContext(project: project, ext: ext)
        def task = project.tasks.create('unsafe', OutputTask)
        task.outputExtension.set('.xir')
        task.outputFormat.convention('beautified')
        context.configureXirOutput(task, null, null, false, 'mixed content')
        assertEquals('beautified', task.outputFormat.get())
        assertFalse(task.xirStructuralIndentation.get())
        ext.defaults.xirOutputFormat.set('beautified')
        assertEquals('compact', task.outputFormat.get())
        assertFalse(task.xirStructuralIndentation.get())
    }

    @Test
    void "qualified overrides do not change stylesheet parameters"() {
        def project = ProjectBuilder.builder().build()
        def ext = new LineagePipelineExtension(defaults: new LineageDefaults(project))
        ext.defaults.xirOutputFormat.set('beautified')
        def context = new LineagePipelineContext(project: project, ext: ext)
        def stage = new LineageStage('extractLineageObservations')
        stage.parameter('outputFormat', 'stylesheet-value')
        stage.taskProperty('normalizeDomain::outputFormat', project.provider { 'compact' })
        LineageStageContracts.validateSource('plsql', 'sql', [(stage.name): stage])
        def task = project.tasks.create('normalized', OutputTask)
        task.outputExtension.set('.xir')
        context.configureXirOutput(task, stage, 'normalizeDomain', true, '')
        assertEquals('compact', task.outputFormat.get())
        assertEquals('stylesheet-value', stage.parameters.outputFormat)
        stage.taskProperty('missing::outputFormat', 'beautified')
        assertThrows(GradleException) { LineageStageContracts.validateSource('plsql', 'sql', [(stage.name): stage]) }
        assertThrows(GradleException) { LineageStageContracts.outputFormat('pretty', 'test') }
    }

    @Test
    void "replacement provenance stays unsafe and unused task properties fail"() {
        def project = ProjectBuilder.builder().build()
        def context = new LineagePipelineContext(project: project)
        def stage = new LineageStage('extractLineageObservations')
        stage.replaceWith('customObserve')
        assertFalse(context.builtInSourceTransforms([stages: [(stage.name): stage]]))
        stage.taskProperty('outputFormat', 'beautified')
        assertThrows(GradleException) {
            LineageStageContracts.validateSource('plsql', 'sql', [(stage.name): stage])
        }
        stage.taskProperties.clear()
        stage.taskProperty('filterDefinitions::outputFormat', 'compact')
        stage.parameter('filterDefinitions::custom', 'value')
        LineageStageContracts.validateSource('plsql', 'sql', [(stage.name): stage])
        def uniform = new LineageStage('stitchLineage')
        uniform.taskProperty('outputFormat', 'beautified')
        assertThrows(GradleException) { LineageStageContracts.validateUniform([(uniform.name): uniform]) }
        uniform.taskProperties.clear()
        uniform.taskProperty('postProcessApps::outputFormat', 'compact')
        LineageStageContracts.validateUniform([(uniform.name): uniform])
    }
}
