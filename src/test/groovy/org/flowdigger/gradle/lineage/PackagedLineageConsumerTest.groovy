package org.flowdigger.gradle.lineage

import groovy.json.JsonSlurper
import groovy.xml.XmlSlurper
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertTrue

class PackagedLineageConsumerTest {
    @TempDir
    File tempDir

    @Test
    void "sql parser resumes when shared parser state is missing"() {
        def companionRepo = System.getProperty('maven.repo.local')
        def pluginRoot = new File(System.getProperty('user.dir'))
        def antlrBuild = new File(pluginRoot.parentFile, 'gradle-antlr-plugin')
        Assumptions.assumeTrue(companionRepo != null && antlrBuild.isDirectory(),
                'Requires locally published companion artifacts and the shared parser checkout')
        def version = System.getProperty('lineage.test.version')
        def localRepo = new File(tempDir, 'maven')
        def consumer = new File(tempDir, 'consumer')
        def origin = new File(tempDir, 'origin')
        consumer.mkdirs()
        origin.mkdirs()
        installPlugin(localRepo, pluginRoot, new File(System.getProperty('lineage.test.jar')), version)
        writeOrigin(origin)
        writeConsumer(consumer, localRepo, origin, version)
        def settings = new File(consumer, 'settings.gradle')
        settings.text = settings.text.replace('pluginManagement {',
                "pluginManagement {\n  includeBuild('${quote(antlrBuild)}')")
                .replace('    gradlePluginPortal()',
                "    maven { url = uri('${quote(new File(companionRepo))}') }\n    gradlePluginPortal()")
        settings << "\nincludeBuild('${quote(antlrBuild)}')\n"
        def build = new File(consumer, 'build.gradle')
        ['xml', 'ooxml', 'antlr.java', 'antlr.plsql'].each { id ->
            build.text = build.text.replace("id 'org.flowdigger.${id}' version '1.0.1'",
                    "id 'org.flowdigger.${id}' version '1.1.2'")
        }

        run(consumer, 'parseLineageSources')
        def parse = new File(consumer, 'build/lineage/1.parse/sql/db/ast')
        def complete = new File(parse, 'alpha/loader.xir')
        def missing = new File(parse, 'alpha/keep.xir')
        def state = new File(consumer, 'build/xmlast-state/parsePlsqlSourcesDb.txt')
        assertTrue(complete.isFile())
        assertTrue(missing.isFile())
        assertTrue(state.isFile())
        complete.text = 'retained AST'
        assertTrue(complete.setLastModified(System.currentTimeMillis() + 60000))
        assertTrue(missing.delete())
        assertTrue(state.delete())

        def resumed = run(consumer, 'parseLineageSources')
        assertTrue(resumed.output.contains('[SKIP] alpha/loader.sql'), resumed.output)
        assertEquals('retained AST', complete.text)
        assertTrue(missing.isFile())
        assertTrue(state.isFile())
    }

    @Test
    void "java parser migration preserves unowned XML and observes only selected format"() {
        def companionRepo = System.getProperty('maven.repo.local')
        Assumptions.assumeTrue(companionRepo != null, 'Requires locally published 1.1.2 companion artifacts')
        def version = System.getProperty('lineage.test.version')
        def localRepo = new File(tempDir, 'maven')
        def consumer = new File(tempDir, 'consumer')
        def origin = new File(tempDir, 'origin')
        consumer.mkdirs()
        origin.mkdirs()
        installPlugin(localRepo, new File(System.getProperty('user.dir')),
                new File(System.getProperty('lineage.test.jar')), version)
        writeOrigin(origin)
        writeConsumer(consumer, localRepo, origin, version)
        def settings = new File(consumer, 'settings.gradle')
        settings.text = settings.text.replace('    gradlePluginPortal()',
                "    maven { url = uri('${quote(new File(companionRepo))}') }\n    gradlePluginPortal()")
        def build = new File(consumer, 'build.gradle')
        ['xml', 'ooxml', 'antlr.java', 'antlr.plsql'].each { id ->
            build.text = build.text.replace("id 'org.flowdigger.${id}' version '1.0.1'",
                    "id 'org.flowdigger.${id}' version '1.1.2'")
        }
        def profiles = new File(consumer, 'profiles.gradle')
        profiles.text = '''
lineagePipeline.profiles {
  profile('java') {
    stages { stage('parseLineageSources') { parameter('targetExtension', '.xml') } }
  }
}
'''
        run(consumer, 'extractLineageObservations')
        def parse = new File(consumer, 'build/lineage/1.parse/java/app/ast/example')
        def observation = new File(consumer, 'build/lineage/2.observe/java/app/example/App.xir')
        def xml = new File(parse, 'App.xml')
        assertTrue(xml.isFile())
        assertTrue(xml.text.contains('>package</t>'))
        assertTrue(observation.isFile())
        def expected = observation.text.replaceAll(/\s+(?=[()])/, '')
        def manifest = new File(consumer, 'build/lineage/1.parse/.lineage-managed/parseJavaSourcesApp.json')
        assertTrue(manifest.delete())
        profiles.text = ''
        run(consumer, 'extractLineageObservations')
        assertTrue(xml.isFile(), 'Unowned XML must remain untouched')
        assertTrue(new File(parse, 'App.xir').isFile())
        assertEquals(expected, observation.text.replaceAll(/\s+(?=[()])/, ''))
        def javaSource = new File(origin, 'java/example/App.java')
        def validJava = javaSource.text
        javaSource.text = 'package example; class App { void broken( {'
        git(origin, 'add', 'java/example/App.java')
        commit(origin)
        def failed = GradleRunner.create().withProjectDir(consumer)
                .withArguments('extractLineageObservations', '--no-configuration-cache', '--max-workers=2').buildAndFail()
        assertTrue(failed.output.contains('[FAILURE]'), failed.output)
        assertFalse(failed.output.contains('> Task :observeJavaApp'), failed.output)
        assertTrue(xml.isFile(), 'Unowned XML must survive failed parsing')
        javaSource.text = validJava
        git(origin, 'add', 'java/example/App.java')
        commit(origin)
        run(consumer, 'extractLineageObservations')
        assertEquals(expected, observation.text.replaceAll(/\s+(?=[()])/, ''))
        profiles.text = '''
lineagePipeline.profiles {
  profile('java') {
    stages { stage('parseLineageSources') { parameter('targetExtension', '.xml') } }
  }
}
'''
        run(consumer, 'extractLineageObservations')
        assertTrue(xml.isFile())
        assertFalse(new File(parse, 'App.xir').exists(), 'Manifest-owned XIR should be pruned')
        assertEquals(expected, observation.text.replaceAll(/\s+(?=[()])/, ''))
        profiles.text = ''
        build << '''
tasks.configureEach {
  if (name == 'parseJavaSourcesApp') targetExtension.set('.ast.xml')
}
'''
        def customExtension = run(consumer, 'extractLineageObservations')
        assertTrue(new File(parse, 'App.ast.xml').isFile(), customExtension.output + "\n" + parse.listFiles().toList())
        assertFalse(xml.exists(), 'Manifest-owned XML should be pruned')
        assertFalse(observation.exists())
        assertEquals(expected, new File(observation.parentFile, 'App.ast.xir').text.replaceAll(/\s+(?=[()])/, ''))
    }

    @Test
    void "local release observations honor global formats and preserve evidence"() {
        def companionRepo = System.getProperty('maven.repo.local')
        Assumptions.assumeTrue(companionRepo != null, 'Requires locally published 1.1.2 companion artifacts')
        def version = System.getProperty('lineage.test.version')
        def localRepo = new File(tempDir, 'maven')
        def consumer = new File(tempDir, 'consumer')
        def origin = new File(tempDir, 'origin')
        consumer.mkdirs()
        origin.mkdirs()
        installPlugin(localRepo, new File(System.getProperty('user.dir')),
                new File(System.getProperty('lineage.test.jar')), version)
        writeOrigin(origin)
        writeConsumer(consumer, localRepo, origin, version)
        def settings = new File(consumer, 'settings.gradle')
        settings.text = settings.text.replace('    gradlePluginPortal()',
                "    maven { url = uri('${quote(new File(companionRepo))}') }\n    gradlePluginPortal()")
        def build = new File(consumer, 'build.gradle')
        ['xml', 'ooxml', 'antlr.java', 'antlr.plsql'].each { id ->
            build.text = build.text.replace("id 'org.flowdigger.${id}' version '1.0.1'",
                    "id 'org.flowdigger.${id}' version '1.1.2'")
        }
        new File(consumer, 'profiles.gradle').text = '''
lineagePipeline {
  defaults { xirOutputFormat.set(providers.gradleProperty('xirFormat').orElse('beautified')) }
}
'''
        write(consumer, 'snapshot.xsl', '''
<xsl:stylesheet xmlns:xsl="http://www.w3.org/1999/XSL/Transform" version="3.0">
  <xsl:strip-space elements="*"/>
  <xsl:mode on-no-match="shallow-copy"/>
</xsl:stylesheet>
''')
        build << '''
tasks.register('snapshotObservations', org.flowdigger.gradle.xml.XsltTask) {
  dependsOn('extractLineageObservations')
  stylesheet.set(file('snapshot.xsl'))
  source(fileTree('build/lineage/2.observe') {
    include 'raw-sql/**/*.xir', 'sql/**/*.xir', 'selected-sql/**/*.xir', 'java/**/*.xir'
  })
  outputDir.set(layout.buildDirectory.dir('observation-snapshot'))
  outputExtension.set('.xml')
}
'''
        def arguments = ['extractLineageObservations', '-PxirFormat=beautified',
                         '--configuration-cache', '--max-workers=2']
        def first = GradleRunner.create().withProjectDir(consumer).withArguments(arguments).build()
        assertTrue(first.output.contains('BUILD SUCCESSFUL'))
        def roots = ['raw-sql/db', 'sql/db', 'selected-sql/db', 'java/app']
        def snapshots = [:]
        roots.each { relative ->
            def directory = new File(consumer, "build/lineage/2.observe/${relative}")
            def files = []
            directory.eachFileRecurse { if (it.name.endsWith('.xir')) files << it }
            assertFalse(files.empty, relative)
            files.each { file ->
                assertTrue(file.text.contains('\n  ('), file.path)
                snapshots[file] = file.text.replaceAll(/\s+(?=[()])/, '')
            }
        }
        GradleRunner.create().withProjectDir(consumer).withArguments(arguments).build()
        def repeat = GradleRunner.create().withProjectDir(consumer).withArguments(arguments).build()
        assertTrue(repeat.output.contains('Configuration cache entry reused.'), repeat.output)
        assertTrue(repeat.output.contains(':observeSqlDb UP-TO-DATE'), repeat.output)
        run(consumer, 'snapshotObservations', '-PxirFormat=beautified')
        def semanticSnapshots = [:]
        def snapshotRoot = new File(consumer, 'build/observation-snapshot')
        snapshotRoot.eachFileRecurse { file ->
            if (file.name.endsWith('.xml')) {
                semanticSnapshots[file] = groovy.xml.XmlUtil.serialize(new groovy.xml.XmlParser().parse(file))
            }
        }
        assertFalse(semanticSnapshots.isEmpty())
        GradleRunner.create().withProjectDir(consumer).withArguments(
                'extractLineageObservations', '-PxirFormat=compact', '--configuration-cache', '--max-workers=2').build()
        snapshots.each { file, expected ->
            assertEquals(expected, file.text.replaceAll(/\s+(?=[()])/, ''), file.path)
            assertFalse(file.text.contains('\n  ('), file.path)
        }
        run(consumer, 'snapshotObservations', '-PxirFormat=compact', '--rerun-tasks')
        semanticSnapshots.each { file, expected ->
            assertEquals(expected, groovy.xml.XmlUtil.serialize(new groovy.xml.XmlParser().parse(file)), file.path)
        }
        run(consumer, 'snapshotObservations', '-PxirFormat=beautified')
        snapshots.keySet().each { file -> assertTrue(file.text.contains('\n  ('), file.path) }
        semanticSnapshots.each { file, expected ->
            assertEquals(expected, groovy.xml.XmlUtil.serialize(new groovy.xml.XmlParser().parse(file)), file.path)
        }
        write(consumer, 'custom-observe.xsl', '''
<xsl:stylesheet xmlns:xsl="http://www.w3.org/1999/XSL/Transform" version="3.0">
  <xsl:template match="/">
    <lineage><procedure name="alpha.loader"><label xml:space="preserve"> before <b/> after </label><space xml:space="preserve"><xsl:text> </xsl:text></space></procedure></lineage>
  </xsl:template>
</xsl:stylesheet>
''')
        new File(consumer, 'profiles.gradle') << '''
lineagePipeline.profiles {
  profile('plsql') {
    stages { stage('extractLineageObservations') { stylesheet('observe', file('custom-observe.xsl')) } }
  }
}
'''
        def fallback = run(consumer, 'extractLineageObservations', '-PxirFormat=beautified')
        ['observeSqlDb', 'normalizeSqlDomainDb', 'filterSqlDefinitionsDb'].each { name ->
            assertTrue(fallback.output.contains(":${name}: using compact XIR"), fallback.output)
        }
        def customOutputs = snapshots.keySet().findAll { !it.path.contains('/java/') }
        assertTrue(customOutputs.findAll { it.path.contains('/selected-sql/') }.any {
            it.text.contains('" before "')
        })
        customOutputs.each { file ->
            assertFalse(file.text.contains('\n  ('), file.path)
            if (file.path.contains('/selected-sql/') && !file.text.contains('" before "')) return
            assertTrue(file.text.contains('" before "'), file.text)
            assertTrue(file.text.contains('" after "'), file.text)
            assertTrue(file.text.contains('" "'), file.text)
        }
    }

    @Test
    void "packaged default layout preserves lineage evidence"() {
        def dependency = new ProcessBuilder('python3', '-c', 'import yaml').redirectErrorStream(true).start()
        def dependencyOutput = dependency.inputStream.getText('UTF-8')
        Assumptions.assumeTrue(dependency.waitFor() == 0, "System Python lacks PyYAML: ${dependencyOutput}")
        def jar = new File(System.getProperty('lineage.test.jar'))
        def assets
        new URLClassLoader([jar.toURI().toURL()] as URL[], ClassLoader.platformClassLoader).withCloseable { loader ->
            assets = LineageAssets.extractPackaged(new File(tempDir, 'assets'), loader)
        }
        def input = new File(tempDir, 'input')
        def output = new File(tempDir, 'output')
        write(input, 'lineage.json', '''
{"schema":"uniform","nodes":[{"id":"alpha.input","label":"alpha.input"},
{"id":"alpha.output","label":"alpha.output"}],
"edges":[{"id":"flow","source":"alpha.input","target":"alpha.output",
"kind":"direct-flow","resolution":"PROVEN","evidence":["source.sql#L1"]}]}
''')
        def process = new ProcessBuilder('python3', new File(assets, '8.export/python/main.py').absolutePath,
                input.absolutePath, output.absolutePath).directory(tempDir).redirectErrorStream(true).start()
        def log = process.inputStream.getText('UTF-8')
        assertEquals(0, process.waitFor(), log)
        def graph = new JsonSlurper().parse(new File(output, 'lineage.json'))
        assertEquals(1, graph.metadata.connected_component_count)
        assertEquals('PROVEN', graph.edges[0].resolution)
        assertEquals(['source.sql#L1'], graph.edges[0].evidence)
        assertTrue(graph.nodes[0].is_source)
        assertTrue(graph.nodes[1].is_sink)
    }

    @Test
    void "published jar runs real companion plugins and removes only managed stale outputs"() {
        def version = System.getProperty('lineage.test.version')
        def jar = new File(System.getProperty('lineage.test.jar'))
        def pluginRoot = new File(System.getProperty('user.dir'))
        def localRepo = new File(tempDir, 'maven')
        def projectDir = new File(tempDir, 'consumer')
        def origin = new File(tempDir, 'origin')
        projectDir.mkdirs()
        origin.mkdirs()
        installPlugin(localRepo, pluginRoot, jar, version)
        writeOrigin(origin)
        writeConsumer(projectDir, localRepo, origin, version)

        def first = run(projectDir, 'publishLineage', 'assertProfilePrecedence')
        assertTrue(first.output.contains(':prepareSqlMetadata'))
        assertTrue(first.output.contains(':generateConfigQuery'))
        assertTrue(new File(projectDir, 'sources/docs/active/example.docx').isFile())
        assertTrue(new File(projectDir, 'build/lineage/2.observe/ooxml/active/example.xml').isFile())
        def configuration = new XmlSlurper().parse(new File(projectDir,
                'build/lineage/2.observe/configuration/source.xml'))
        assertEquals('generated', configuration.@marker.text())

        def merged = new XmlSlurper().parse(new File(projectDir, 'build/lineage/5.merge/direct-flows.merged.xml'))
        def flows = merged.'direct-flow'
        assertTrue(flows.any { it.@language.text() == 'sql' && it.@source.text() == 'alpha.source_table' &&
                it.@target.text() == 'alpha.destination' })
        assertTrue(flows.any { it.@language.text() == 'java' && it.@operation.text() != '' &&
                it.@source.text().contains('example.App') })
        def stitched = new XmlSlurper().parse(new File(projectDir, 'build/lineage/6.stitch/stitched-lineage.xml'))
        def declaration = stitched.'declared-links'.'declared-link'.find {
            it.@source.text() == 'alpha.destination' && it.@target.text() == 'beta.input'
        }
        assertEquals('DECLARED', declaration.@'resolution-status'.text())
        assertTrue(declaration.evidence.size() > 0)
        ['graphml/lineage.graphml', 'rdf/lineage.rdf', 'json/lineage.json', 'graph/lineage.json',
         'app/graphml/example-application.graphml', 'app/rdf/example-application.rdf',
         'app/json/example-application.json'].each {
            assertTrue(new File(projectDir, "build/lineage/9.publish/artifacts/${it}").isFile(), it)
        }
        assertFalse(new File(projectDir, 'build/lineage/9.publish/artifacts/graph/.venv').exists())
        def assets = new File(projectDir, '.gradle/lineage-assets').listFiles().findAll { it.isDirectory() }
        assertEquals(1, assets.size())
        assertTrue(new File(assets[0], '2.observe/xsl/sql/extract.xsl').isFile())
        assertTrue(new File(assets[0], '2.observe/xsl/sql/table-flow-common.xsl').isFile())

        def directDir = new File(projectDir, 'build/lineage/3.direct-flow/sql/db')
        def loader = new File(origin, 'sql/alpha/loader.sql')
        def validLoader = loader.text
        def cachedParse = GradleRunner.create().withProjectDir(projectDir)
                .withArguments('parseLineageSources', '--configuration-cache', '--max-workers=2')
        cachedParse.build()
        loader.text = 'CREATE OR REPLACE PROCEDURE alpha.broken IS BEGIN SELECT FROM; END; /'
        git(origin, 'add', 'sql/alpha/loader.sql')
        commit(origin)
        def invalid = cachedParse.build()
        assertTrue(invalid.output.contains('Configuration cache entry reused.'))
        assertTrue(invalid.output.contains('[FAILURE] Parse failed for'))
        assertFalse(new File(projectDir, 'build/lineage/1.parse/sql/db/ast/alpha/loader.xir').exists())
        run(projectDir, 'publishLineage')
        assertFalse(new File(directDir, 'alpha/loader.xml').exists())
        merged = new XmlSlurper().parse(new File(projectDir, 'build/lineage/5.merge/direct-flows.merged.xml'))
        assertFalse(merged.'direct-flow'.any { it.@target.text() == 'alpha.destination' })

        loader.text = validLoader
        git(origin, 'add', 'sql/alpha/loader.sql')
        commit(origin)
        run(projectDir, 'publishLineage')
        assertTrue(new File(directDir, 'alpha/loader.xml').isFile())

        new File(directDir, 'unmanaged.keep').text = 'keep'
        git(origin, 'rm', 'sql/alpha/loader.sql')
        commit(origin)
        run(projectDir, 'publishLineage')
        assertFalse(new File(projectDir, 'build/lineage/1.parse/sql/db/ast/alpha/loader.xir').exists())
        assertFalse(new File(projectDir, 'build/lineage/2.observe/raw-sql/db/alpha/loader.xir').exists())
        assertFalse(new File(projectDir, 'build/lineage/2.observe/sql/db/alpha/loader.xir').exists())
        assertFalse(new File(directDir, 'alpha/loader.xml').exists())
        assertTrue(new File(directDir, 'alpha/keep.xml').isFile())
        assertEquals('keep', new File(directDir, 'unmanaged.keep').text)
        merged = new XmlSlurper().parse(new File(projectDir, 'build/lineage/5.merge/direct-flows.merged.xml'))
        assertFalse(merged.'direct-flow'.any { it.@target.text() == 'alpha.destination' })

        git(origin, 'rm', 'sql/alpha/keep.sql', 'sql/beta/load.sql')
        commit(origin)
        run(projectDir, 'publishLineage')
        assertFalse(new File(directDir, 'alpha/keep.xml').exists())
        assertFalse(new File(directDir, 'beta/load.xml').exists())
        assertEquals('keep', new File(directDir, 'unmanaged.keep').text)
        merged = new XmlSlurper().parse(new File(projectDir, 'build/lineage/5.merge/direct-flows.merged.xml'))
        assertFalse(merged.'direct-flow'.any { it.@language.text() == 'sql' })
        stitched = new XmlSlurper().parse(new File(projectDir, 'build/lineage/6.stitch/stitched-lineage.xml'))
        assertTrue(stitched.'declared-links'.'declared-link'.any {
            it.@'resolution-status'.text() == 'UNRESOLVED'
        })
        def cacheRunner = GradleRunner.create().withProjectDir(projectDir)
                .withArguments('validateLineage', '--configuration-cache', '--max-workers=2',
                        '-x', 'fdToCanonical', '-x', 'ooxmlToCanonical', '-x', 'ooxmlTablesToXir')
        cacheRunner.build()
        def cached = cacheRunner.build()
        assertTrue(cached.output.contains('Configuration cache entry reused.'))
        assertTrue(cached.output.contains(':syncLineageRepoOrigin'))

        write(projectDir, 'input/exchange.xml', '''
<model xmlns="http://www.opengroup.org/xsd/archimate/3.0/"
       xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
  <elements><element identifier="app-1" xsi:type="ApplicationComponent">
    <name>Importer</name>
    <documentation>```xml&lt;app&gt;&lt;distributions&gt;&lt;distribution class-code="MOVE"/&gt;
      &lt;/distributions&gt;&lt;/app&gt;```</documentation>
  </element></elements>
  <diagrams><view><node elementRef="app-1" x="10"/></view></diagrams>
</model>
''')
        new File(projectDir, 'build.gradle') << '''
tasks.register('generateArchitecture', Copy) {
  from('input/exchange.xml')
  into(layout.buildDirectory.dir('architecture-input'))
}
lineagePipeline {
  architectureModelFile = layout.buildDirectory.file('architecture-input/exchange.xml')
  architecture {
    inputFormat.set('archimate-exchange')
    stylesheet.set(defaults.file('6.stitch/xsl/archi2model.xsl'))
    dependsOn('generateArchitecture')
  }
}
'''
        run(projectDir, 'stitchLineage')
        def converted = new File(projectDir, 'build/lineage/6.stitch/architecture-conversion/model.xml')
        assertTrue(converted.isFile())
        assertTrue(converted.text.contains('Importer'))
        assertFalse(converted.text.contains('elementRef'))
        assertTrue(new File(projectDir, 'build/lineage/6.stitch/lineage/app/xml/importer.xml').isFile())

        def profiles = new File(projectDir, 'profiles.gradle')
        profiles.text = profiles.text
                .replace("transform.set('xquery')", "transform.set('xslt')")
                .replace("query('configuration', generatedQuery)",
                        "stylesheet('configuration', defaults.file('2.observe/xsl/config/identity-config.xsl'))")
                .replace("parameter('marker', 'generated')", '')
        run(projectDir, 'generateConfiguration')
        configuration = new XmlSlurper().parse(new File(projectDir, 'build/lineage/2.observe/configuration/source.xml'))
        assertEquals('MOVE', configuration.class.@'class-code'.text())
        assertEquals('', configuration.@marker.text())

        run(projectDir, 'publishLineage')
        ['6.stitch/lineage/app/xir/importer.xir', '8.export/app/graphml/importer.graphml',
         '8.export/app/rdf/importer.rdf', '8.export/app/json/importer.json',
         '9.publish/artifacts/app/graphml/importer.graphml'].each {
            assertTrue(new File(projectDir, "build/lineage/${it}").isFile(), it)
        }
        ['8.export/app/graphml/example-application.graphml', '8.export/app/rdf/example-application.rdf',
         '8.export/app/json/example-application.json', '9.publish/artifacts/app/json/example-application.json'].each {
            assertFalse(new File(projectDir, "build/lineage/${it}").exists(), it)
        }
        write(projectDir, 'input/exchange.xml', '''
<model xmlns="http://www.opengroup.org/xsd/archimate/3.0/"><elements/></model>
''')
        run(projectDir, 'publishLineage')
        ['6.stitch/lineage/app/xir/importer.xir', '8.export/app/graphml/importer.graphml',
         '8.export/app/rdf/importer.rdf', '8.export/app/json/importer.json',
         '9.publish/artifacts/app/graphml/importer.graphml'].each {
            assertFalse(new File(projectDir, "build/lineage/${it}").exists(), it)
        }

        def buildFile = new File(projectDir, 'build.gradle')
        buildFile.text = buildFile.text.replace("      sourceSet('config') {", '''
      sourceSet('duplicateConfig') {
        profile.set('config')
        sourceDirectory.set('configuration')
        includes.set(['**/*.xml'])
      }
      sourceSet('config') {''')
        def collision = GradleRunner.create().withProjectDir(projectDir)
                .withArguments('generateConfiguration', '--no-configuration-cache', '--max-workers=2')
                .buildAndFail()
        assertTrue(collision.output.contains('has already been copied there'), collision.output)
    }

    @Test
    void "parser force defaults to false and profile override reparses selected files"() {
        def version = System.getProperty('lineage.test.version')
        def pluginRoot = new File(System.getProperty('user.dir'))
        def localRepo = new File(tempDir, 'maven')
        def projectDir = new File(tempDir, 'consumer')
        def origin = new File(tempDir, 'origin')
        projectDir.mkdirs()
        origin.mkdirs()
        installPlugin(localRepo, pluginRoot, new File(System.getProperty('lineage.test.jar')), version)
        writeOrigin(origin)
        writeConsumer(projectDir, localRepo, origin, version)

        run(projectDir, 'parseLineageSources')
        def outputs = [
                new File(projectDir, 'build/lineage/1.parse/sql/db/ast/alpha/loader.xir'),
                new File(projectDir, 'build/lineage/1.parse/java/app/ast/example/App.xir')
        ]
        outputs.each { assertTrue(it.isFile(), "Missing parsed output ${it}") }
        outputs.each {
            it.text = 'retained AST'
            assertTrue(it.setLastModified(System.currentTimeMillis() + 60000))
        }

        def incremental = run(projectDir, 'parseLineageSources')
        outputs.each { assertEquals('retained AST', it.text) }
        assertTrue(incremental.output.contains('[SKIP] alpha/loader.sql'), incremental.output)
        assertTrue(incremental.output.contains('[SKIP] example/App.java'), incremental.output)

        def profiles = new File(projectDir, 'profiles.gradle')
        profiles << '''
lineagePipeline.profiles {
  ['plsql', 'java'].each { name ->
    profile(name) {
      stages { stage('parseLineageSources') { parameter('force', true) } }
    }
  }
}
'''
        run(projectDir, 'parseLineageSources')
        outputs.each {
            assertTrue(it.isFile(), "Missing forced output ${it}")
            assertTrue(it.text != 'retained AST', "Parser did not regenerate ${it}")
        }

        profiles.text = profiles.text.replace("parameter('force', true)", "parameter('force', false)")
        outputs.each {
            it.text = 'retained again'
            assertTrue(it.setLastModified(System.currentTimeMillis() + 60000))
        }
        run(projectDir, 'parseLineageSources')
        outputs.each { assertEquals('retained again', it.text) }
    }

    @Test
    void "managed outputs follow parser overrides and empty source sets"() {
        def version = System.getProperty('lineage.test.version')
        def pluginRoot = new File(System.getProperty('user.dir'))
        def localRepo = new File(tempDir, 'maven')
        def projectDir = new File(tempDir, 'consumer')
        def origin = new File(tempDir, 'origin')
        projectDir.mkdirs()
        origin.mkdirs()
        installPlugin(localRepo, pluginRoot, new File(System.getProperty('lineage.test.jar')), version)
        writeOrigin(origin)
        write(origin, 'java/example/Other.java', 'package example; class Other { String value; }')
        write(origin, 'java/example/Ignored.java', 'package example; class Ignored { String value; }')
        write(origin, 'configuration/spare.xml', '<distribution-definition/>')
        git(origin, 'add', '.')
        commit(origin)
        writeConsumer(projectDir, localRepo, origin, version)
        def consumerBuild = new File(projectDir, 'build.gradle')
        def configuredBuild = consumerBuild.text
        consumerBuild.text = configuredBuild.replace("sourceDirectory.set('java')", "sourceDirectory.set('missing-java')")
        2.times {
            def failure = GradleRunner.create().withProjectDir(projectDir)
                    .withArguments('parseLineageSources', '--no-configuration-cache', '--max-workers=2')
                    .buildAndFail()
            assertTrue(failure.output.contains('missing-java'), failure.output)
        }
        consumerBuild.text = configuredBuild
        def profiles = new File(projectDir, 'profiles.gradle')
        profiles << '''
lineagePipeline.profiles {
  profile('java') {
    stages {
      stage('parseLineageSources') {
        parameter('targetExtension', '.xir')
        parameter('includes', ['example/*.java'])
        parameter('excludes', ['**/Ignored.java'])
      }
    }
  }
  profile('plsql') {
    stages { stage('parseLineageSources') { parameter('targetExtension', '.xml') } }
  }
}
'''
        run(projectDir, 'deriveDirectFlows')
        def parse = new File(projectDir, 'build/lineage/1.parse/java/app/ast/example')
        def observe = new File(projectDir, 'build/lineage/2.observe/java/app/example')
        def configParse = new File(projectDir, 'build/lineage/1.parse/config/config/files')
        def configObserve = new File(projectDir, 'build/lineage/2.observe/configuration')
        assertTrue(new File(parse, 'App.xir').isFile())
        assertTrue(new File(parse, 'Other.xir').isFile())
        assertFalse(new File(parse, 'Ignored.xir').exists())
        assertTrue(new File(observe, 'App.xir').isFile())
        assertTrue(new File(observe, 'Other.xir').isFile())
        assertTrue(new File(projectDir, 'build/lineage/1.parse/sql/db/ast/alpha/loader.xml').isFile())
        assertTrue(new File(projectDir, 'build/lineage/3.direct-flow/sql/db/alpha/loader.xml').isFile())
        assertTrue(new File(configParse, 'spare.xml').isFile())
        assertTrue(new File(configObserve, 'spare.xml').isFile())
        new File(parse, 'unmanaged.keep').text = 'keep'
        new File(observe, 'unmanaged.keep').text = 'keep'

        def manifest = new File(projectDir, 'build/lineage/1.parse/.lineage-managed/observeConfigConfig.json')
        def successfulManifest = manifest.text
        def query = new File(projectDir, 'config-template.xq')
        def validQuery = query.text
        query.text = 'not a valid XQuery!'
        def failedTransform = GradleRunner.create().withProjectDir(projectDir)
                .withArguments('generateConfiguration', '--no-configuration-cache', '--max-workers=2')
                .buildAndFail()
        assertTrue(failedTransform.output.contains('observeConfigConfig'), failedTransform.output)
        assertEquals(successfulManifest, manifest.text)
        query.text = validQuery

        profiles.text = profiles.text
                .replace("parameter('targetExtension', '.xir')", "parameter('targetExtension', '.xml')")
                .replace("parameter('includes', ['example/*.java'])", "parameter('includes', ['example/App.java'])")
        git(origin, 'rm', 'configuration/spare.xml')
        commit(origin)
        run(projectDir, 'deriveDirectFlows')
        assertFalse(new File(parse, 'App.xir').exists())
        assertFalse(new File(parse, 'Other.xir').exists())
        assertTrue(new File(parse, 'App.xml').isFile())
        assertFalse(new File(observe, 'Other.xir').exists())
        assertTrue(new File(observe, 'App.xir').isFile())
        assertFalse(new File(configParse, 'spare.xml').exists())
        assertFalse(new File(configObserve, 'spare.xml').exists())
        assertEquals('keep', new File(parse, 'unmanaged.keep').text)

        git(origin, 'rm', 'java/example/App.java', 'java/example/Other.java', 'java/example/Ignored.java',
                'configuration/source.xml')
        commit(origin)
        def emptySources = run(projectDir, 'deriveDirectFlows')
        assertFalse(new File(parse, 'App.xml').exists())
        assertFalse(new File(observe, 'App.xir').exists())
        assertFalse(new File(configParse, 'source.xml').exists())
        assertFalse(new File(configObserve, 'source.xml').exists())
        assertEquals('keep', new File(parse, 'unmanaged.keep').text)
        assertEquals('keep', new File(observe, 'unmanaged.keep').text)
        def javaFlows = new File(projectDir, 'build/lineage/3.direct-flow/java/app/direct-flow.app.xml')
        assertTrue(javaFlows.isFile())
        assertFalse(javaFlows.text.contains('example.App'), "${emptySources.output}\n${javaFlows.text}")
        run(projectDir, 'publishLineage')
        def merged = new XmlSlurper().parse(new File(projectDir, 'build/lineage/5.merge/direct-flows.merged.xml'))
        assertFalse(merged.'direct-flow'.any { it.@language.text() == 'java' })
        assertTrue(merged.'direct-flow'.any { it.@language.text() == 'sql' })

        write(origin, 'java/example/App.java', '''
package example;
public class App {
  private String value;
  public String update(String input) { this.value = input; return this.value; }
}
''')
        write(origin, 'configuration/source.xml', '<distribution-definition/>')
        git(origin, 'add', '.')
        commit(origin)
        run(projectDir, 'deriveDirectFlows')
        assertTrue(new File(parse, 'App.xml').isFile())
        assertTrue(new File(observe, 'App.xir').isFile())
        assertTrue(new File(configParse, 'source.xml').isFile())
        assertTrue(new File(configObserve, 'source.xml').isFile())
        assertTrue(javaFlows.text.contains('example.App'))
    }

    private static void installPlugin(File repo, File root, File jar, String version) {
        assertTrue(jar.isFile(), "Missing assembled plugin jar ${jar}")
        def pom = new File(root, 'build/publications/pluginMaven/pom-default.xml')
        def module = new File(root, 'build/publications/pluginMaven/module.json')
        def marker = new File(root, 'build/publications/lineageConventionsPluginMarkerMaven/pom-default.xml')
        [pom, module, marker].each { assertTrue(it.isFile(), "Missing publication metadata ${it}") }
        ['step1-parse', 'step2-observe', 'step9-publish'].each {
            assertFalse(pom.text.contains(it))
            assertFalse(module.text.contains(it))
        }
        assertTrue(marker.text.contains('lineage-build-logic'))
        def jarDir = new File(repo, "org/flowdigger/gradle/lineage-build-logic/${version}")
        def markerDir = new File(repo, "org/flowdigger/lineage/org.flowdigger.lineage.gradle.plugin/${version}")
        jarDir.mkdirs()
        markerDir.mkdirs()
        new File(jarDir, "lineage-build-logic-${version}.jar").bytes = jar.bytes
        new File(jarDir, "lineage-build-logic-${version}.pom").bytes = pom.bytes
        new File(jarDir, "lineage-build-logic-${version}.module").bytes = module.bytes
        new File(markerDir, "org.flowdigger.lineage.gradle.plugin-${version}.pom").bytes = marker.bytes
        new ZipFile(jar).withCloseable { zip ->
            ['org/flowdigger/gradle/lineage/pipeline/step1/Step1ParseTasksRegistrar.class',
             'org/flowdigger/gradle/lineage/pipeline/step9/Step9PublishTasksRegistrar.class',
             'org/flowdigger/gradle/lineage/assets/2.observe/xsl/sql/extract.xsl',
             'org/flowdigger/gradle/lineage/assets/8.export/python/main.py'].each {
                assertTrue(zip.getEntry(it) != null, "Missing jar entry ${it}")
            }
            assertFalse(zip.entries().toList().any { it.name.contains('/.venv/') || it.name.endsWith('.pyc') })
        }
    }

    private static void writeOrigin(File origin) {
        write(origin, 'sql/alpha/.keep', '')
        write(origin, 'sql/alpha/loader.sql', '''
CREATE OR REPLACE PACKAGE BODY alpha.loader AS
  PROCEDURE first IS
  BEGIN
    INSERT INTO alpha.destination SELECT id FROM alpha.source_table;
    second;
  END first;
  PROCEDURE second IS
  BEGIN
    INSERT INTO alpha.final_table SELECT id FROM alpha.destination;
  END second;
END loader;
/
''')
        write(origin, 'sql/alpha/keep.sql', '''
CREATE OR REPLACE PROCEDURE alpha.keep IS
BEGIN
  INSERT INTO alpha.kept SELECT id FROM alpha.other;
END keep;
/
''')
        write(origin, 'sql/beta/load.sql', '''
CREATE OR REPLACE PROCEDURE beta.load_data IS
BEGIN
  INSERT INTO beta.output_table SELECT id FROM beta.input;
END load_data;
/
''')
        write(origin, 'java/example/App.java', '''
package example;
public class App {
  private String value;
  public String update(String input) { this.value = input; return this.value; }
}
''')
        write(origin, 'configuration/source.xml', '''
<distribution-definition>
  <class class-code="MOVE" source-schema="alpha" target-schema="beta">
    <transfer source-table="destination" target-table="input"/>
  </class>
</distribution-definition>
''')
        git(origin, '-c', 'init.templateDir=/dev/null', 'init', '-b', 'main')
        git(origin, 'add', '.')
        commit(origin)
    }

    private static void writeConsumer(File project, File repo, File origin, String version) {
        write(project, 'settings.gradle', """
pluginManagement {
  repositories {
    maven { url = uri('${quote(repo)}') }
    gradlePluginPortal()
    mavenCentral()
  }
}
rootProject.name = 'packaged-lineage-consumer'
""")
        write(project, 'build.gradle', """
plugins {
  id 'base'
  id 'org.flowdigger.lineage' version '${version}'
  id 'org.flowdigger.xml' version '1.0.1' apply false
  id 'org.flowdigger.ooxml' version '1.0.1' apply false
  id 'org.flowdigger.python' version '1.0.1' apply false
  id 'org.flowdigger.antlr.java' version '1.0.1' apply false
  id 'org.flowdigger.antlr.plsql' version '1.0.1' apply false
}
repositories { mavenCentral() }
def metadata = layout.projectDirectory.file('metadata.ready')
tasks.register('prepareSqlMetadata') {
  outputs.file(metadata)
  doLast { metadata.asFile.text = 'ready' }
}
tasks.register('prepareDocument', Copy) {
  from('input/example.docx')
  into('sources/docs/active')
}
gradle.projectsEvaluated {
  tasks.named('ooxmlToCanonical') { dependsOn('prepareDocument') }
}
lineagePipeline {
  sourceRoot = file('sources').absolutePath
  buildRoot = file('build/lineage').absolutePath
  architectureModelFile = file('model.xml')
  schemaNames = ['alpha', 'beta']
  repos {
    repo {
      uri.set('${quote(origin)}')
      ref.set('main')
      sourceSet('db') {
        parserPlugin.set('org.flowdigger.antlr.plsql')
        sourceDirectory.set('sql')
        includes.set(['**/*.sql'])
        stages { stage('parseLineageSources') { parameter('parallelism', 1) } }
      }
      sourceSet('app') {
        parserPlugin.set('org.flowdigger.antlr.java')
        sourceDirectory.set('java')
        includes.set(['**/*.java'])
      }
      sourceSet('config') {
        profile.set('config')
        sourceDirectory.set('configuration')
        includes.set(['**/*.xml'])
      }
    }
  }
  stages {
    stage('exportLineageArtifacts') {
      asset('layoutScript', file('layout.py'))
      asset('requirements', file('empty-requirements.txt'))
      parameter('layout::pythonExecutable', 'python3')
      parameter('appJson::pythonExecutable', 'python3')
    }
  }
}
apply from: 'profiles.gradle'
tasks.register('assertProfilePrecedence') {
  doLast {
    assert tasks.named('parsePlsqlSourcesDb').get().parallelism.get() == 1
  }
}
""")
        write(project, 'profiles.gradle', '''
def generatedQuery = layout.buildDirectory.file('generated/config.xq')
def queryTemplate = layout.projectDirectory.file('config-template.xq')
def generateQuery = tasks.register('generateConfigQuery') {
  inputs.file(queryTemplate)
  outputs.file(generatedQuery)
  doLast {
    generatedQuery.get().asFile.parentFile.mkdirs()
    generatedQuery.get().asFile.text = queryTemplate.asFile.text
  }
}
lineagePipeline {
  profiles {
    profile('plsql') {
      stages {
        stage('parseLineageSources') {
          dependsOn('prepareSqlMetadata')
          parameter('parallelism', 2)
        }
        stage('mergeDirectFlows') {
          stylesheet('callTree', defaults.file('2.observe/xsl/sql/call-tree-indexer.xsl'))
        }
      }
    }
    profile('java') {
      stages {
        stage('deriveDirectFlows') {
          stylesheet('directFlow', defaults.file('3.direct-flow/xsl/direct-flow-java-merged.xsl'))
        }
      }
    }
    profile('config') {
      stages {
        stage('extractLineageObservations') {
          transform.set('xquery')
          query('configuration', generatedQuery)
          dependsOn(generateQuery)
          parameter('marker', 'generated')
        }
      }
    }
  }
}
''')
        write(project, 'config-template.xq', '''
declare variable $marker external;
<distribution-definition marker="{$marker}">{/distribution-definition/class}</distribution-definition>
''')
        write(project, 'model.xml', '''
<model>
  <applicationcomponent name="Example application">
    <app>
      <database name="alpha"><calls><call name="loader.first"/></calls></database>
      <distributions><distribution class-code="MOVE"/></distributions>
    </app>
  </applicationcomponent>
</model>
''')
        write(project, 'layout.py', '''
import pathlib
import shutil
import sys
source, target = map(pathlib.Path, sys.argv[1:3])
target.mkdir(parents=True, exist_ok=True)
for file in source.glob("*.json"):
    shutil.copyfile(file, target / file.name)
''')
        write(project, 'empty-requirements.txt', '')
        writeDocument(new File(project, 'input/example.docx'))
    }

    private static void writeDocument(File file) {
        file.parentFile.mkdirs()
        new ZipOutputStream(file.newOutputStream()).withCloseable { zip ->
            [
                    '[Content_Types].xml': '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"/>',
                    '_rels/.rels': '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"/>',
                    'word/document.xml': '''<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:body><w:tbl><w:tr><w:tc><w:p><w:r><w:t>Example</w:t></w:r></w:p></w:tc></w:tr></w:tbl></w:body>
</w:document>'''
            ].each { path, contents ->
                zip.putNextEntry(new ZipEntry(path))
                zip.write(contents.getBytes('UTF-8'))
                zip.closeEntry()
            }
        }
    }

    private static void write(File root, String path, String content) {
        def file = new File(root, path)
        file.parentFile.mkdirs()
        file.setText(content, 'UTF-8')
    }

    private static String quote(File file) {
        file.absolutePath.replace('\\', '\\\\').replace("'", "\\'")
    }

    private static void commit(File directory) {
        git(directory, '-c', 'user.name=Lineage Fixture', '-c', 'user.email=fixture@example.invalid',
                '-c', 'commit.gpgsign=false', '-c', 'core.hooksPath=/dev/null',
                'commit', '-m', 'Update synthetic fixture')
    }

    private static void git(File directory, String... args) {
        def process = new ProcessBuilder((['git', '-C', directory.absolutePath] + args.toList()) as List<String>)
                .redirectErrorStream(true).start()
        def output = process.inputStream.getText('UTF-8')
        assertEquals(0, process.waitFor(), output)
    }

    private static def run(File project, String... tasks) {
        GradleRunner.create().withProjectDir(project)
                .withArguments((tasks.toList() + ['--no-configuration-cache', '--max-workers=2', '--console=plain']) as List<String>)
                .build()
    }
}
