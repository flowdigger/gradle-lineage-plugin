package org.flowdigger.gradle.lineage

import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import static org.gradle.testkit.runner.TaskOutcome.SUCCESS
import static org.gradle.testkit.runner.TaskOutcome.SKIPPED
import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertTrue

class LineagePluginSanityTest {
    @TempDir
    File testProjectDir

    @Test
    void "registers lifecycle tasks and keeps publish graph reachable"() {
        writeSettingsWithBuilds(testProjectDir)
        writeLineageBuild(testProjectDir)

        def tasksResult = runner(testProjectDir)
                .withArguments('tasks', '--all')
                .build()

        [
                'parseLineageSources',
                'extractLineageObservations',
                'deriveDirectFlows',
                'validateDirectFlows',
                'mergeDirectFlows',
                'stitchLineage',
                'validateLineage',
                'exportLineageArtifacts',
                'publishLineage'
        ].each { taskName ->
            assertTrue(tasksResult.output.contains(taskName), "Expected task not found: ${taskName}")
        }

        def dryRun = runner(testProjectDir)
                .withArguments('publishLineage', '-m')
                .build()

        ['validateDirectFlows', 'mergeDirectFlows', 'stitchLineage', 'validateLineage', 'exportLineageArtifacts', 'publishLineage'].each { taskName ->
            assertTrue(dryRun.output.contains(":${taskName} SKIPPED"), "Expected dry-run graph to include ${taskName}")
        }
    }

    @Test
    void "clean preserves parse stage and removes later stages"() {
        writeSettingsWithBuilds(testProjectDir)
        writeLineageBuild(testProjectDir)

        def buildRoot = new File(testProjectDir, 'lineage-uniform')
        new File(buildRoot, '1.parse/sql').mkdirs()
        new File(buildRoot, '2.observe/sql').mkdirs()
        new File(buildRoot, '9.publish/artifacts').mkdirs()
        new File(buildRoot, '2.observe/sql/probe.txt').text = 'probe'

        def result = runner(testProjectDir)
                .withArguments('clean')
                .build()

        assertEquals(SUCCESS, result.task(':clean').outcome)
        assertTrue(new File(buildRoot, '1.parse').exists(), "1.parse must be preserved")
        assertFalse(new File(buildRoot, '2.observe').exists(), "2.observe must be removed")
        assertFalse(new File(buildRoot, '9.publish').exists(), "9.publish must be removed")
    }

    @Test
    void "clean preserves parse stage inside Gradle build directory"() {
        writeSettingsWithBuilds(testProjectDir)
        writeLineageBuild(testProjectDir, null, false, true, '''
  buildRoot = layout.buildDirectory.dir('nested/lineage').get().asFile.absolutePath
''')

        def buildRoot = new File(testProjectDir, 'build/nested/lineage')
        new File(buildRoot, '1.parse/sql').mkdirs()
        new File(buildRoot, '1.parse/sql/ast.xir').text = 'cached'
        new File(buildRoot, '2.observe/sql').mkdirs()
        new File(testProjectDir, 'build/other').mkdirs()

        def cleanRunner = runner(testProjectDir)
        cleanRunner.withArguments('clean', '--configuration-cache').build()

        assertTrue(new File(buildRoot, '1.parse/sql/ast.xir').isFile())
        assertFalse(new File(buildRoot, '2.observe').exists())
        assertFalse(new File(testProjectDir, 'build/other').exists())
        cleanRunner.withArguments('clean', '--configuration-cache').build()
        def reused = cleanRunner.withArguments('clean', '--configuration-cache').build()
        assertTrue(reused.output.contains('Configuration cache entry reused.'))
        new File(buildRoot, '3.direct-flow').mkdirs()
        cleanRunner.withArguments('clean', '--configuration-cache').build()
        assertTrue(new File(buildRoot, '1.parse/sql/ast.xir').isFile())
        assertFalse(new File(buildRoot, '3.direct-flow').exists())
        runner(testProjectDir).withArguments('cleanAllLineage').build()
        assertFalse(buildRoot.exists())
    }

    @Test
    void "registers language specific observe and direct-flow tasks for sql and java"() {
        writeSettingsWithBuilds(testProjectDir)
        writeLineageBuild(testProjectDir, null, true)

        def tasksResult = runner(testProjectDir)
                .withArguments('tasks', '--all')
                .build()

        [
                'observeSqlSql',
                'observeJavaJava',
                'deriveSqlDirectFlowsSql',
                'deriveJavaDirectFlowsJava'
        ].each { taskName ->
            assertTrue(tasksResult.output.contains(taskName), "Expected language task not found: ${taskName}")
        }
    }

    @Test
    void "VRE Java coverage check is opt in"() {
        writeSettingsWithBuilds(testProjectDir)
        writeLineageBuild(testProjectDir, null, true)

        def skipped = runner(testProjectDir)
                .withArguments('verifyVreJavaLineageCoverage', '-x', 'postProcessApps')
                .build()
        assertEquals(SKIPPED, skipped.task(':verifyVreJavaLineageCoverage').outcome)

        def enabled = runner(testProjectDir)
                .withArguments('verifyVreJavaLineageCoverage', '-x', 'postProcessApps',
                        '-PverifyVreJavaLineageCoverage=true')
                .buildAndFail()
        assertTrue(enabled.output.contains('Missing stitched app artifact for coverage validation'))
    }

    @Test
    void "profile replacements run prerequisites and expose outputs to following stages"() {
        writeSettingsWithBuilds(testProjectDir)
        writeLineageBuild(testProjectDir, null, false, false, '''
  def parseDir = layout.buildDirectory.dir('custom/parse')
  def observeDir = layout.buildDirectory.dir('custom/observe')
  tasks.register('prepareMetadata') {
    doLast { file('prepared.txt').text = 'prepared' }
  }
  def parseTask = tasks.register('customParse') {
    doLast {
      assert file('prepared.txt').text == 'prepared'
      parseDir.get().asFile.mkdirs()
      new File(parseDir.get().asFile, 'parsed.xml').text = '<ast/>'
    }
  }
  tasks.register('customObserve') {
    doLast {
      assert new File(parseDir.get().asFile, 'parsed.xml').isFile()
      observeDir.get().asFile.mkdirs()
      new File(observeDir.get().asFile, 'observed.xir').text = '<flow-graph/>'
    }
  }
  profiles {
    profile('java') {
      stages {
        stage('parseLineageSources') {
          dependsOn('prepareMetadata')
          replaceWith(parseTask)
          outputDirectory.set(parseDir)
        }
        stage('extractLineageObservations') {
          replaceWith('customObserve')
          outputDirectory.set(observeDir)
        }
      }
    }
  }
''')

        def result = runner(testProjectDir)
                .withArguments('verifyExtractLineageObservationsJavaOutput', '-x', 'syncLineageRepos')
                .build()

        assertEquals(SUCCESS, result.task(':prepareMetadata').outcome)
        assertEquals(SUCCESS, result.task(':customParse').outcome)
        assertEquals(SUCCESS, result.task(':customObserve').outcome)
        assertTrue(new File(testProjectDir, 'build/custom/observe/observed.xir').isFile())
    }

    @Test
    void "replacement without declared output fails clearly"() {
        writeSettingsWithBuilds(testProjectDir)
        writeLineageBuild(testProjectDir, null, false, false, '''
  tasks.register('customParse')
  profiles {
    profile('java') {
      stages {
        stage('parseLineageSources') { replaceWith('customParse') }
      }
    }
  }
''')

        def result = runner(testProjectDir).withArguments('tasks').buildAndFail()
        assertTrue(result.output.contains("must declare outputDirectory"))
    }

    @Test
    void "replacement must create its declared output"() {
        writeSettingsWithBuilds(testProjectDir)
        writeLineageBuild(testProjectDir, null, false, false, '''
  tasks.register('customParse')
  profiles {
    profile('java') {
      stages {
        stage('parseLineageSources') {
          replaceWith('customParse')
          outputDirectory.set(layout.buildDirectory.dir('missing-output'))
        }
      }
    }
  }
''')
        def result = runner(testProjectDir)
                .withArguments('verifyParseLineageSourcesJavaOutput', '-x', 'syncLineageRepos')
                .buildAndFail()
        assertTrue(result.output.contains("did not produce directory"))
    }

    @Test
    void "custom SQL indexes must be complete within every schema"() {
        writeSettingsWithBuilds(testProjectDir)
        writeLineageBuild(testProjectDir, null, true, false, '''
  def output = layout.buildDirectory.dir('custom/sql-merge')
  tasks.register('customSqlMerge') {
    doLast {
      def root = output.get().asFile
      def indexes = new File(root, 'sql-index')
      indexes.mkdirs()
      new File(root, 'direct-flows.merged.xml').text = '<direct-flows-merged/>'
      new File(indexes, 'call-tree.alpha.xml').text = '<calls/>'
      new File(indexes, 'procedure.alpha.xml').text = '<procedures/>'
      new File(indexes, 'table-index.beta.xml').text = '<tables/>'
    }
  }
  profiles {
    profile('plsql') {
      stages {
        stage('mergeDirectFlows') {
          replaceWith('customSqlMerge')
          outputDirectory.set(output)
        }
      }
    }
  }
''')
        runner(testProjectDir).withArguments('assembleSqlIndices', '-x', 'validateDirectFlows').build()
        def assembled = new File(testProjectDir, 'lineage-uniform/5.merge/sql-index')
        def staged = new File(testProjectDir, 'lineage-uniform/6.stitch/lineage')
        staged.mkdirs()
        assembled.listFiles().each { new File(staged, it.name).bytes = it.bytes }
        def result = runner(testProjectDir)
                .withArguments('verifyCallAppSqlInputs', '-x', 'stageStitchInputs')
                .buildAndFail()
        assertTrue(result.output.contains('Missing SQL index resource'))
    }

    @Test
    void "custom SQL index output reports missing and conflicting files and supports cache reuse"() {
        writeSettingsWithBuilds(testProjectDir)
        writeLineageBuild(testProjectDir, null, true, false, '''
  def output = layout.buildDirectory.dir('custom/sql-merge')
  def mode = providers.gradleProperty('indexMode').orElse('complete')
  tasks.register('customSqlMerge') {
    inputs.property('indexMode', mode)
    doLast {
      def root = output.get().asFile
      def indexes = new File(root, 'sql-index')
      indexes.mkdirs()
      indexes.listFiles().each { it.delete() }
      new File(root, 'direct-flows.merged.xml').text = '<direct-flows-merged/>'
      ['call-tree', 'procedure', 'table-index'].each { prefix ->
        if (mode.get() != 'missing' || prefix != 'procedure') {
          new File(indexes, prefix + '.alpha.xml').text = '<index/>'
        }
      }
      if (mode.get() == 'conflict') new File(indexes, 'call-tree.alpha.xir').text = '(index)'
    }
  }
  profiles {
    profile('plsql') {
      stages {
        stage('mergeDirectFlows') {
          replaceWith('customSqlMerge')
          outputDirectory.set(output)
        }
      }
    }
  }
''')
        def customRunner = runner(testProjectDir)
        def missing = customRunner.withArguments('assembleSqlIndices', '-x', 'validateDirectFlows',
                '-PindexMode=missing', '--configuration-cache').buildAndFail()
        assertTrue(missing.output.contains('must produce procedure.<schema>.{xml,xir}'), missing.output)
        def conflict = customRunner.withArguments('assembleSqlIndices', '-x', 'validateDirectFlows',
                '-PindexMode=conflict', '--configuration-cache').buildAndFail()
        assertTrue(conflict.output.contains('Conflicting SQL index outputs: call-tree.alpha'), conflict.output)
        customRunner.withArguments('assembleSqlIndices', '-x', 'validateDirectFlows',
                '--configuration-cache').build()
        def reused = customRunner.withArguments('assembleSqlIndices', '-x', 'validateDirectFlows',
                '--configuration-cache').build()
        assertTrue(reused.output.contains('Configuration cache entry reused.'), reused.output)
    }

    @Test
    void "cross project replacement resolves after child project evaluation"() {
        writeSettingsWithBuilds(testProjectDir)
        new File(testProjectDir, 'settings.gradle') << "\ninclude 'child'\n"
        def child = new File(testProjectDir, 'child')
        child.mkdirs()
        new File(child, 'build.gradle').text = '''
def prepared = rootProject.layout.projectDirectory.file('prepared.txt')
def output = rootProject.layout.buildDirectory.dir('custom/cross-project')
tasks.register('customParse') {
  inputs.file(prepared)
  outputs.dir(output)
  doLast {
    assert prepared.asFile.isFile()
    output.get().asFile.mkdirs()
    new File(output.get().asFile, 'parsed.xml').text = '<ast/>'
  }
}
'''
        writeLineageBuild(testProjectDir, null, false, false, '''
  def prepared = layout.projectDirectory.file('prepared.txt')
  tasks.register('prepareMetadata') {
    outputs.file(prepared)
    doLast { prepared.asFile.text = 'ready' }
  }
  profiles {
    profile('java') {
      stages {
        stage('parseLineageSources') {
          dependsOn('prepareMetadata')
          replaceWith(':child:customParse')
          outputDirectory.set(layout.buildDirectory.dir('custom/cross-project'))
        }
      }
    }
  }
''')
        def crossProjectRunner = runner(testProjectDir)
        def result = crossProjectRunner
                .withArguments('verifyParseLineageSourcesJavaOutput', '-x', 'syncLineageRepos', '--configuration-cache')
                .build()
        assertEquals(SUCCESS, result.task(':prepareMetadata').outcome)
        assertEquals(SUCCESS, result.task(':child:customParse').outcome)
        assertTrue(new File(testProjectDir, 'build/custom/cross-project/parsed.xml').isFile())
        def reused = crossProjectRunner
                .withArguments('verifyParseLineageSourcesJavaOutput', '-x', 'syncLineageRepos', '--configuration-cache')
                .build()
        assertTrue(reused.output.contains('Configuration cache entry reused.'))
    }

    @Test
    void "missing cross project replacement has actionable diagnostic"() {
        writeSettingsWithBuilds(testProjectDir)
        new File(testProjectDir, 'settings.gradle') << "\ninclude 'child'\n"
        new File(testProjectDir, 'child').mkdirs()
        writeLineageBuild(testProjectDir, null, false, false, '''
  profiles {
    profile('java') {
      stages {
        stage('parseLineageSources') {
          replaceWith(':child:missingParse')
          outputDirectory.set(layout.buildDirectory.dir('custom/missing'))
        }
      }
    }
  }
''')
        def result = runner(testProjectDir).withArguments('tasks').buildAndFail()
        assertTrue(result.output.contains("Replacement task ':child:missingParse'"), result.output)
        assertTrue(result.output.contains('was not found'), result.output)
        def buildFile = new File(testProjectDir, 'build.gradle')
        buildFile.text = buildFile.text.replace(':child:missingParse', ':missing:missingParse')
        result = runner(testProjectDir).withArguments('tasks').buildAndFail()
        assertTrue(result.output.contains("Replacement task ':missing:missingParse'"), result.output)
        assertTrue(result.output.contains('was not found'), result.output)
    }

    @Test
    void "rejects parser extensions unsupported by observation stages"() {
        writeSettingsWithBuilds(testProjectDir)
        writeLineageBuild(testProjectDir, null, false, false, '''
  profiles {
    profile('java') {
      stages {
        stage('parseLineageSources') { parameter('targetExtension', '.json') }
      }
    }
  }
''')
        def result = runner(testProjectDir).withArguments('tasks').buildAndFail()
        assertTrue(result.output.contains("requires targetExtension '.xir' or an extension ending in '.xml'"), result.output)
    }

    @Test
    void "uniform replacements preserve ordering and propagate declared outputs"() {
        writeSettingsWithBuilds(testProjectDir)
        writeLineageBuild(testProjectDir, null, false, false, '''
  def stitched = layout.buildDirectory.file('custom/stitched.xml')
  def validation = layout.buildDirectory.dir('custom/validation')
  def exported = layout.buildDirectory.dir('custom/export')
  def published = layout.buildDirectory.dir('custom/published')
  tasks.register('prepareUniform') { doLast { file('uniform-ready').text = 'ready' } }
  def customStitch = tasks.register('customStitch') {
    doLast {
      assert file('uniform-ready').text == 'ready'
      stitched.get().asFile.parentFile.mkdirs()
      stitched.get().asFile.text = '<stitched-lineage/>'
    }
  }
  tasks.register('customValidation') {
    doLast {
      assert stitched.get().asFile.text == '<stitched-lineage/>'
      validation.get().asFile.mkdirs()
    }
  }
  tasks.register('customExport') {
    doLast {
      assert validation.get().asFile.isDirectory()
      exported.get().asFile.mkdirs()
      new File(exported.get().asFile, 'artifact.txt').text = 'exported'
    }
  }
  tasks.register('customPublish') {
    doLast {
      assert new File(exported.get().asFile, 'artifact.txt').text == 'exported'
      published.get().asFile.mkdirs()
      new File(published.get().asFile, 'published.txt').text = 'published'
    }
  }
  stages {
    stage('stitchLineage') {
      dependsOn('prepareUniform')
      replaceWith(customStitch)
      outputFile.set(stitched)
    }
    stage('validateLineage') {
      replaceWith('customValidation')
      outputDirectory.set(validation)
    }
    stage('exportLineageArtifacts') {
      replaceWith('customExport')
      outputDirectory.set(exported)
    }
    stage('publishLineage') {
      replaceWith('customPublish')
      outputDirectory.set(published)
    }
  }
''')
        def result = runner(testProjectDir)
                .withArguments('publishLineage', '-x', 'mergeDirectFlows')
                .build()
        assertEquals(SUCCESS, result.task(':prepareUniform').outcome)
        assertEquals(SUCCESS, result.task(':customStitch').outcome)
        assertEquals(SUCCESS, result.task(':customValidation').outcome)
        assertEquals(SUCCESS, result.task(':customExport').outcome)
        assertEquals(SUCCESS, result.task(':customPublish').outcome)
        assertEquals('published', new File(testProjectDir, 'build/custom/published/published.txt').text)
    }

    @Test
    void "validates declaration references even when both flow references exist"() {
        writeSettingsWithBuilds(testProjectDir)
        writeLineageBuild(testProjectDir)
        def stitched = new File(testProjectDir, 'lineage-uniform/6.stitch/stitched-lineage.xml')
        stitched.parentFile.mkdirs()
        stitched.text = '''
<stitched-lineage>
  <stitched-flow direct-flow-id="from"/>
  <stitched-flow direct-flow-id="to"/>
  <stitch-link from-direct-flow-id="from" to-direct-flow-id="to"
               evidence-kind="declared-distribution" declaration-id="missing"/>
</stitched-lineage>
'''
        def failed = runner(testProjectDir)
                .withArguments('validateStitchLinkReferences', '-x', 'stitchLineage')
                .buildAndFail()
        assertTrue(failed.output.contains('missing declaration-id=1 samples=[missing]'))
        assertTrue(failed.output.contains('missing to-direct-flow-id=0'))

        stitched.text = stitched.text.replace(
                '<stitched-flow direct-flow-id="from"/>',
                '<declared-link id="missing"/><stitched-flow direct-flow-id="from"/>')
        def passed = runner(testProjectDir)
                .withArguments('validateStitchLinkReferences', '-x', 'stitchLineage')
                .build()
        assertEquals(SUCCESS, passed.task(':validateStitchLinkReferences').outcome)
    }

    @Test
    void "accepts configured appSticherStylesheet override path"() {
        writeSettingsWithBuilds(testProjectDir)
        def customStylesheet = new File(testProjectDir, 'lineage/call-app.custom.xsl')
        customStylesheet.parentFile.mkdirs()
        customStylesheet.text = """
<xsl:stylesheet xmlns:xsl="http://www.w3.org/1999/XSL/Transform" version="3.0">
  <xsl:template match="/">
    <ok/>
  </xsl:template>
</xsl:stylesheet>
""".stripIndent()
        writeLineageBuild(testProjectDir, customStylesheet.absolutePath)

        def result = runner(testProjectDir)
                .withArguments('tasks', '--all')
                .build()

        assertTrue(result.output.contains('publishLineage'))
    }

    @Test
    void "fails fast on missing appSticherStylesheet override path"() {
        writeSettingsWithBuilds(testProjectDir)
        writeLineageBuild(testProjectDir, new File(testProjectDir, 'missing/call-app.xsl').absolutePath)

        def result = runner(testProjectDir)
                .withArguments('tasks', '--all')
                .buildAndFail()

        assertTrue(result.output.contains('Configured appSticherStylesheet does not exist'))
    }

    @Test
    void "uses packaged default assets without plugin source checkout"() {
        writeSettingsWithBuilds(testProjectDir)
        writeLineageBuild(testProjectDir, null, true, false, '', '''
tasks.register('printLineageDefaults') {
  def stitcher = lineagePipeline.defaults.file('6.stitch/xsl/call-app.xsl')
  def sqlXsl = lineagePipeline.defaults.dir('2.observe/xsl/sql')
  doLast {
    println "DEFAULT_STITCHER=" + stitcher.get().asFile.absolutePath
    println "DEFAULT_SQL_DIR=" + sqlXsl.get().asFile.absolutePath
  }
}
''')

        def result = runner(testProjectDir)
                .withArguments('printLineageDefaults', 'tasks', '--all')
                .build()

        def stitcher = new File(result.output.readLines().find { it.startsWith('DEFAULT_STITCHER=') }.substring('DEFAULT_STITCHER='.length()))
        def sqlDir = new File(result.output.readLines().find { it.startsWith('DEFAULT_SQL_DIR=') }.substring('DEFAULT_SQL_DIR='.length()))
        def cacheRoot = new File(testProjectDir, '.gradle/lineage-assets').canonicalFile
        assertTrue(stitcher.isFile(), "Packaged default stylesheet must be extracted: ${stitcher}")
        assertTrue(stitcher.canonicalPath.startsWith(cacheRoot.path), "Expected packaged asset under ${cacheRoot}, got ${stitcher}")
        assertTrue(new File(sqlDir, 'table-flow-common.xsl').isFile(), 'xsl:include siblings must be extracted alongside')
        def hashDirs = cacheRoot.listFiles().findAll { it.isDirectory() && !it.name.contains('.tmp') }
        assertEquals(1, hashDirs.size())
        ['2.observe/xsl/sql/extract.xsl', '4.validate-direct-flow/schematron/direct-flow-validation.sch',
         '7.validate-lineage/schematron/validate-lineage.sch', '8.export/python/main.py'].each {
            assertTrue(new File(hashDirs[0], it).isFile(), "Missing packaged asset ${it}")
        }
        assertTrue(result.output.contains('publishLineage'))
    }

    @Test
    void "accepts default asset provider as appSticherStylesheet"() {
        writeSettingsWithBuilds(testProjectDir)
        writeLineageBuild(testProjectDir, null, false, false, '''
  appSticherStylesheet = defaults.file('6.stitch/xsl/call-app.xsl')
''', '''
tasks.register('printStitcher') {
  def path = lineagePipeline.appSticherStylesheet
  doLast { println "STITCHER=" + path }
}
''')

        def result = runner(testProjectDir)
                .withArguments('printStitcher')
                .build()

        def line = result.output.readLines().find { it.startsWith('STITCHER=') }
        assertTrue(line != null && line.endsWith('6.stitch/xsl/call-app.xsl'.replace('/', File.separator)), "Unexpected stitcher path: ${line}")
    }

    @Test
    void "readme wrapper pattern imports packaged default stylesheet"() {
        writeSettingsWithBuilds(testProjectDir)
        new File(testProjectDir, 'src/main/xsl').mkdirs()
        new File(testProjectDir, 'src/main/xsl/call-app-overrides.xsl').text = '<xsl:stylesheet version="3.0" xmlns:xsl="http://www.w3.org/1999/XSL/Transform"/>'
        writeLineageBuild(testProjectDir, null, false, false, '', '''
def callAppDefault = lineagePipeline.defaults.file('6.stitch/xsl/call-app.xsl').get().asFile
def callAppWrapper = layout.buildDirectory.file('lineage-xsl/call-app.xsl').get().asFile
callAppWrapper.parentFile.mkdirs()
callAppWrapper.text = """<xsl:stylesheet version="3.0" xmlns:xsl="http://www.w3.org/1999/XSL/Transform">
  <xsl:import href="${callAppDefault.toURI()}"/>
  <xsl:include href="${file('src/main/xsl/call-app-overrides.xsl').toURI()}"/>
</xsl:stylesheet>
"""

lineagePipeline {
  appSticherStylesheet = callAppWrapper
}
''')

        runner(testProjectDir).withArguments('tasks').build()

        def wrapper = new File(testProjectDir, 'build/lineage-xsl/call-app.xsl')
        def importHref = (wrapper.text =~ /xsl:import href="([^"]+)"/)[0][1]
        assertTrue(new File(new URI(importHref)).isFile(), "Imported default must exist: ${importHref}")
        assertTrue(importHref.contains('.gradle/lineage-assets/'))
    }

    @Test
    void "fails listing available assets for unknown default path"() {
        writeSettingsWithBuilds(testProjectDir)
        writeLineageBuild(testProjectDir, null, false, false, '', '''
tasks.register('printMissing') {
  def missing = lineagePipeline.defaults.file('6.stitch/xsl/does-not-exist.xsl')
  doLast { println missing.get().asFile }
}
''')

        def result = runner(testProjectDir)
                .withArguments('printMissing')
                .buildAndFail()

        assertTrue(result.output.contains("Unknown lineage default asset '6.stitch/xsl/does-not-exist.xsl'"))
        assertTrue(result.output.contains('6.stitch/xsl/call-app.xsl'))
    }

    private static GradleRunner runner(File projectDir) {
        GradleRunner.create()
                .withProjectDir(projectDir)
                .withPluginClasspath()
                .forwardOutput()
    }

    private static void writeSettingsWithBuilds(File projectDir) {
        writeStubCompanionPlugins(projectDir)
        new File(projectDir, 'settings.gradle').text = """
rootProject.name = 'lineage-plugin-sanity'
""".stripIndent()
    }

    private static void writeLineageBuild(File projectDir, String appSticherStylesheet = null, boolean includeSqlSourceSet = false,
                                          boolean usePipelineRootOverride = true, String extraPipelineConfig = '', String extraBuildScript = '') {
        def pipelineRoot = new File(System.getProperty('user.dir'), 'pipeline').absolutePath.replace('\\', '\\\\')
        def pipelineRootLine = usePipelineRootOverride ? "ext.set('lineagePluginPipelineRoot', '${pipelineRoot}')" : ''
        def escapedOverridePath = appSticherStylesheet != null ? appSticherStylesheet.replace('\\', '\\\\') : null
        def optionalOverrideBlock = escapedOverridePath != null ? "  appSticherStylesheet = '${escapedOverridePath}'\n" : ""
        def optionalSqlSourceSet = includeSqlSourceSet ? """
      sourceSet('sql') {
        parserPlugin.set('org.flowdigger.antlr.plsql')
        sourceDirectory.set(file('sql'))
        includes.set(['**/*.sql'])
      }
""" : ""
        new File(projectDir, 'build.gradle').text = """
plugins {
  id 'base'
  id 'org.flowdigger.xml' apply false
  id 'org.flowdigger.ooxml' apply false
  id 'org.flowdigger.python' apply false
  id 'org.flowdigger.antlr.java' apply false
  id 'org.flowdigger.antlr.plsql' apply false
  id 'org.flowdigger.lineage'
}

${pipelineRootLine}

lineagePipeline {
  sourceRoot = rootProject.projectDir.absolutePath
  buildRoot = rootProject.file('lineage-uniform').absolutePath
${optionalOverrideBlock}${extraPipelineConfig}
  repos {
    repo {
      uri.set('https://github.com/example/demo-lineage.git')
      ref.set('main')
      sourceSet('java') {
        parserPlugin.set('org.flowdigger.antlr.java')
        sourceDirectory.set(file('src/main/java'))
        includes.set(['**/*.java'])
      }
${optionalSqlSourceSet}
    }
  }
}
${extraBuildScript}
""".stripIndent()
        new File(projectDir, 'src/main/java').mkdirs()
        if (includeSqlSourceSet) {
            new File(projectDir, 'sql').mkdirs()
        }
    }

    private static void writeStubCompanionPlugins(File projectDir) {
        def buildSrcDir = new File(projectDir, 'buildSrc')
        buildSrcDir.mkdirs()
        new File(buildSrcDir, 'build.gradle').text = """
plugins {
  id 'groovy-gradle-plugin'
  id 'java-gradle-plugin'
}

repositories {
  mavenCentral()
  gradlePluginPortal()
}

dependencies {
  implementation gradleApi()
  implementation localGroovy()
}

gradlePlugin {
  plugins {
    xml {
      id = 'org.flowdigger.xml'
      implementationClass = 'org.flowdigger.stub.NoopXmlPlugin'
    }
    ooxml {
      id = 'org.flowdigger.ooxml'
      implementationClass = 'org.flowdigger.stub.NoopOoxmlPlugin'
    }
    python {
      id = 'org.flowdigger.python'
      implementationClass = 'org.flowdigger.stub.NoopPythonPlugin'
    }
    antlrJava {
      id = 'org.flowdigger.antlr.java'
      implementationClass = 'org.flowdigger.stub.NoopAntlrJavaPlugin'
    }
    antlrPlsql {
      id = 'org.flowdigger.antlr.plsql'
      implementationClass = 'org.flowdigger.stub.NoopAntlrPlsqlPlugin'
    }
  }
}
""".stripIndent()

new File(buildSrcDir, 'src/main/groovy/org/flowdigger/stub').mkdirs()
new File(buildSrcDir, 'src/main/groovy/org/flowdigger/gradle/xml').mkdirs()
new File(buildSrcDir, 'src/main/groovy/org/flowdigger/gradle/ooxml').mkdirs()
new File(buildSrcDir, 'src/main/groovy/org/flowdigger/gradle/python').mkdirs()
new File(buildSrcDir, 'src/main/groovy/org/flowdigger/gradle/antlr').mkdirs()

new File(buildSrcDir, 'src/main/groovy/org/flowdigger/stub/NoopPlugins.groovy').text = '''
package org.flowdigger.stub

import org.gradle.api.Plugin
import org.gradle.api.Project

class NoopXmlPlugin implements Plugin<Project> { void apply(Project project) { } }
class NoopOoxmlPlugin implements Plugin<Project> {
    void apply(Project project) {
        project.tasks.register('ooxmlToCanonical', org.flowdigger.gradle.ooxml.OoXmlToCanonicalTask)
    }
}
class NoopPythonPlugin implements Plugin<Project> { void apply(Project project) { } }
class NoopAntlrJavaPlugin implements Plugin<Project> { void apply(Project project) { } }
class NoopAntlrPlsqlPlugin implements Plugin<Project> { void apply(Project project) { } }
'''.stripIndent()

new File(buildSrcDir, 'src/main/groovy/org/flowdigger/stub/DynamicStubTask.groovy').text = '''
package org.flowdigger.stub

import org.gradle.api.DefaultTask
import org.gradle.api.tasks.TaskAction

class DynamicStubTask extends DefaultTask {
    private final Map<String, Object> values = [:]

    Object propertyMissing(String name) {
values.computeIfAbsent(name) { new MutableStub() }
    }

    void propertyMissing(String name, Object value) {
values[name] = value
    }

    Object methodMissing(String name, Object args) {
null
    }

    @TaskAction
    void run() {
// no-op
    }
}

class MutableStub {
    private final Map<String, Object> nested = [:]
    Object value

    Object propertyMissing(String name) {
        nested.computeIfAbsent(name) { new MutableStub() }
    }

    void propertyMissing(String name, Object value) {
        nested[name] = value
    }

    Object methodMissing(String name, Object args) {
        this
    }

    void set(Object value) { this.value = value }
    void from(Object value) { this.value = value }
    void convention(Object value) { if (this.value == null) this.value = value }
    Object dir(Object value) { this.value = value; this }
    Object get() { value }
}
'''.stripIndent()

new File(buildSrcDir, 'src/main/groovy/org/flowdigger/gradle/xml/Tasks.groovy').text = '''
package org.flowdigger.gradle.xml

import org.flowdigger.stub.DynamicStubTask

class XsltTask extends DynamicStubTask { }
class SchematronTask extends DynamicStubTask { }
class XSpecTask extends DynamicStubTask { }
'''.stripIndent()

new File(buildSrcDir, 'src/main/groovy/org/flowdigger/gradle/ooxml/Tasks.groovy').text = '''
package org.flowdigger.gradle.ooxml

import org.flowdigger.stub.DynamicStubTask

class OoXmlToCanonicalTask extends DynamicStubTask { }
'''.stripIndent()

new File(buildSrcDir, 'src/main/groovy/org/flowdigger/gradle/python/Tasks.groovy').text = '''
package org.flowdigger.gradle.python

import org.flowdigger.stub.DynamicStubTask

class PythonRunnerTask extends DynamicStubTask { }
'''.stripIndent()

new File(buildSrcDir, 'src/main/groovy/org/flowdigger/gradle/antlr/Tasks.groovy').text = '''
package org.flowdigger.gradle.antlr

import org.flowdigger.stub.DynamicStubTask
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Internal

abstract class StubAstTask extends DynamicStubTask {
    @Internal abstract Property<String> getTargetExtension()
}
abstract class XmlAstJavaGradleTask extends StubAstTask { }
abstract class XmlAstPlsqlGradleTask extends StubAstTask { }
'''.stripIndent()
    }
}
