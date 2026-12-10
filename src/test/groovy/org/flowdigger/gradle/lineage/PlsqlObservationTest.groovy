package org.flowdigger.gradle.lineage

import groovy.xml.XmlSlurper
import net.sf.saxon.TransformerFactoryImpl
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import javax.xml.transform.stream.StreamResult
import javax.xml.transform.stream.StreamSource

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertTrue

class PlsqlObservationTest {
    @TempDir
    File projectDir

    @Test
    void "observes all procedures and functions in a real PL SQL package AST"() {
        new File(projectDir, 'settings.gradle').text = '''
pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
rootProject.name = 'synthetic-plsql'
'''
        new File(projectDir, 'build.gradle').text = '''
plugins { id 'org.flowdigger.antlr.plsql' version '1.0.1' }
repositories { mavenCentral() }
tasks.named('plsqlXmlAst') {
    sourceDirectory.set(layout.projectDirectory.dir('sql'))
    destinationDirectory.set(layout.buildDirectory.dir('ast'))
    includes.set(['**/*.sql'])
    targetExtension.set('.xml')
    outputFormat.set('beautified')
    compression.set(providers.gradleProperty('compress').map { it.toBoolean() }.orElse(false))
    failOnError.set(true)
}
'''
        def sqlDir = new File(projectDir, 'sql')
        sqlDir.mkdirs()
        new File(sqlDir, 'package.sql').text = '''
CREATE OR REPLACE PACKAGE BODY alpha.loader AS
  PROCEDURE first IS
  BEGIN
    INSERT INTO alpha.destination SELECT id FROM alpha.source_table;
    second;
  END first;
  PROCEDURE second IS
  BEGIN
    INSERT INTO alpha.final_table SELECT id FROM alpha.destination;
    INSERT INTO alpha.final_table SELECT id FROM alpha.consumer;
  END second;
  FUNCTION third RETURN NUMBER IS
  BEGIN
    RETURN 1;
  END third;
END loader;
/
CREATE OR REPLACE FUNCTION alpha.standalone RETURN NUMBER IS
BEGIN
  RETURN 1;
END standalone;
/
CREATE OR REPLACE VIEW alpha.source_view AS SELECT id FROM alpha.source_table;
/
'''
        [false, true].each { compressed ->
            GradleRunner.create().withProjectDir(projectDir)
                    .withArguments('plsqlXmlAst', "-Pcompress=${compressed}", '--no-configuration-cache').build()

            def ast = new File(projectDir, 'build/ast/package.xml')
            assertTrue(ast.isFile(), 'PL/SQL parser must produce an AST')
            def transformer = new TransformerFactoryImpl().newTransformer(
                    new StreamSource(new File('pipeline/2.observe/src/main/xsl/sql/extract.xsl')))
            def result = new StringWriter()
            transformer.transform(new StreamSource(ast), new StreamResult(result))
            def observed = new XmlSlurper().parseText(result.toString())
            assertEquals('alpha.loader', observed.package.@name.text(), "compressed=${compressed}")
            assertEquals(['first', 'second', 'third'], observed.package.procedure.collect { it.@name.text() })
            assertEquals('alpha.destination', observed.package.procedure[0].insert.to.@name.text())
            assertEquals('alpha.source_table', observed.package.procedure[0].insert.from.@name.text())
            assertTrue(observed.package.procedure[0].call.any { it.@procedure.text() == 'second' })
            assertEquals(['alpha.destination', 'alpha.consumer'],
                    observed.package.procedure[1].insert.from.collect { it.@name.text() })
            assertEquals('alpha.standalone', observed.procedure.@name.text(),
                    "compressed=${compressed}, observed lineage: ${result}")
            assertEquals('alpha.source_view', observed.view.@name.text())
            assertEquals('alpha.source_table', observed.view.from.@name.text())
        }
    }
}
