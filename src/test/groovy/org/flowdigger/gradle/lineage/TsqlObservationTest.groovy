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

class TsqlObservationTest {
    @TempDir
    File projectDir

    @Test
    void "observes procedures views DML and EXEC from real T-SQL parser output"() {
        new File(projectDir, 'settings.gradle').text = '''
pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
rootProject.name = 'synthetic-tsql'
'''
        new File(projectDir, 'build.gradle').text = '''
plugins { id 'org.flowdigger.antlr.tsql' version '1.0.1' }
repositories { mavenCentral() }
tasks.named('tsqlXmlAst') {
    sourceDirectory.set(layout.projectDirectory.dir('sql'))
    destinationDirectory.set(layout.buildDirectory.dir('ast'))
    includes.set(['**/*.sql'])
    targetExtension.set('.xml')
    outputFormat.set('beautified')
    failOnError.set(true)
}
'''
        def sqlDir = new File(projectDir, 'sql')
        sqlDir.mkdirs()
        new File(sqlDir, 'example.sql').text = '''
CREATE PROCEDURE alpha.load_data AS
BEGIN
  INSERT INTO alpha.output_table SELECT id FROM alpha.input_table;
  UPDATE alpha.output_table SET id = source.id FROM alpha.input_table source;
  MERGE alpha.output_table AS target USING alpha.input_table AS source
    ON target.id = source.id WHEN MATCHED THEN UPDATE SET id = source.id;
  DELETE FROM alpha.output_table WHERE id IN (SELECT id FROM alpha.input_table);
  EXEC alpha.other_proc;
  EXEC(@dynamicSql);
END;
GO
CREATE VIEW alpha.sample_view AS SELECT id FROM alpha.input_table;
GO
'''
        GradleRunner.create().withProjectDir(projectDir)
                .withArguments('tsqlXmlAst', '--no-configuration-cache').build()

        def ast = new File(projectDir, 'build/ast/example.xml')
        assertTrue(ast.isFile(), 'T-SQL parser must produce an AST')
        def stylesheet = new File('pipeline/2.observe/src/main/xsl/tsql/extract.xsl')
        def transformer = new TransformerFactoryImpl().newTransformer(new StreamSource(stylesheet))
        def result = new StringWriter()
        transformer.transform(new StreamSource(ast), new StreamResult(result))
        def lineage = new XmlSlurper().parseText(result.toString())
        def procedure = lineage.procedure[0]
        assertEquals('alpha.load_data', procedure.@name.text())
        ['insert', 'update', 'merge', 'delete'].each { operation ->
            assertEquals('alpha.output_table', procedure."${operation}".to.@name.text(), operation)
            assertEquals('alpha.input_table', procedure."${operation}".from.@name.text(), operation)
        }
        assertEquals('alpha', procedure.call.@schema.text())
        assertEquals('other_proc', procedure.call.@procedure.text())
        assertEquals('dynamic-or-unresolved-exec', procedure.diagnostic.@kind.text())
        assertEquals('alpha.sample_view', lineage.view.@name.text())
        assertEquals('alpha.input_table', lineage.view.from.@name.text())
    }
}
