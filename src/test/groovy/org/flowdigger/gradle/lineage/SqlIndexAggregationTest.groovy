package org.flowdigger.gradle.lineage

import groovy.xml.MarkupBuilder
import groovy.xml.XmlSlurper
import net.sf.saxon.TransformerFactoryImpl
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import javax.xml.transform.TransformerException
import javax.xml.transform.stream.StreamResult
import javax.xml.transform.stream.StreamSource

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertThrows
import static org.junit.jupiter.api.Assertions.assertTrue

class SqlIndexAggregationTest {
    @TempDir
    File tempDir

    @Test
    void "merges same-schema observations across sources and handles cycles"() {
        def inputs = prepareInputs()
        write(inputs, 'a/root.xml', '''
<lineage schema="alpha" source-set="a"><procedure name="root">
  <call schema="alpha" procedure="leaf"/><insert><to name="dest"/><from name="src"/></insert>
</procedure></lineage>''')
        write(inputs, 'b/leaf.xml', '''
<lineage schema="alpha" source-set="b"><procedure name="leaf" line="4">
  <call schema="alpha" procedure="root"/><insert><to name="dest"/><from name="src"/></insert>
</procedure></lineage>''')
        write(inputs, 'a/duplicate.xml', '''
<lineage schema="alpha" source-set="a"><procedure name="leaf" line="99">
  <call schema="alpha" procedure="root"/><insert><to name="dest"/><from name="src"/></insert>
</procedure></lineage>''')
        write(inputs, 'c/leaf.xml', '''
<lineage schema="beta" source-set="c"><procedure name="leaf">
  <insert><to name="other"/><from name="foreign"/></insert>
</procedure></lineage>''')

        def output = runIndex(inputs)
        def alphaTree = new XmlSlurper().parse(new File(output, 'call-tree.alpha.xml'))
        assertEquals('alpha', alphaTree.@schema.text())
        assertEquals(2, alphaTree.'**'.findAll { it.name() == 'call' && it.@recursive.text() != 'true' }.size())
        assertEquals(1, alphaTree.'**'.findAll { it.name() == 'call' && it.@recursive.text() == 'true' }.size())
        def alphaTables = new XmlSlurper().parse(new File(output, 'table-index.alpha.xml'))
        assertEquals(['leaf', 'root'], alphaTables.table.find { it.@name.text() == 'dest' }.procedure.collect { it.@name.text() })
        assertFalse(alphaTables.table.any { it.@name.text() == 'foreign' })
        def betaTables = new XmlSlurper().parse(new File(output, 'table-index.beta.xml'))
        assertTrue(betaTables.table.any { it.@name.text() == 'foreign' })
        assertFalse(betaTables.table.any { it.@name.text() == 'src' })
        def procedures = new XmlSlurper().parse(new File(output, 'procedure.alpha.xml'))
        assertEquals('2', procedures.@count.text())
    }

    @Test
    void "rejects conflicting definitions in the same schema"() {
        def inputs = prepareInputs()
        write(inputs, 'a/one.xml', '<lineage schema="alpha" source-set="a"><procedure name="p"><insert><to name="a"/></insert></procedure></lineage>')
        write(inputs, 'b/two.xml', '<lineage schema="alpha" source-set="b"><procedure name="p"><insert><to name="b"/></insert></procedure></lineage>')
        def error = assertThrows(TransformerException) { runIndex(inputs) }
        assertTrue(error.message.contains('Conflicting SQL definitions for alpha|procedure|p'))
    }

    @Test
    void "indexes mixed schema files and package names without cross-domain leakage"() {
        def inputs = prepareInputs()
        write(inputs, 'a/mixed.xml', '''
<lineage source-set="a">
  <package name="alpha.loader">
    <procedure name="loader.first" schema="alpha"><call schema="alpha" procedure="loader.second" resolution-status="APPROXIMATE"/>
      <insert><to name="dest"/><from name="src"/></insert></procedure>
    <procedure name="loader.second" schema="alpha"><insert><to name="result"/><from name="dest"/></insert></procedure>
  </package>
  <package name="alpha.other"><procedure name="other.second" schema="alpha">
    <insert><to name="other"/><from name="src"/></insert></procedure></package>
  <procedure name="loader.second" schema="beta"><insert><to name="secret"/><from name="foreign"/></insert></procedure>
</lineage>''')
        def output = runIndex(inputs)
        def alphaTree = new XmlSlurper().parse(new File(output, 'call-tree.alpha.xml'))
        assertTrue(alphaTree.'**'.any { it.name() == 'call' && it.@name.text() == 'loader.first' &&
                it.call.any { child -> child.@name.text() == 'loader.second' &&
                        child.@'resolution-status'.text() == 'APPROXIMATE' } })
        def alphaTables = new XmlSlurper().parse(new File(output, 'table-index.alpha.xml'))
        assertTrue(alphaTables.table.find { it.@name.text() == 'dest' }.procedure.any { it.@name.text() == 'loader.first' })
        assertFalse(alphaTables.table.any { it.@name.text() == 'secret' })
        def betaTables = new XmlSlurper().parse(new File(output, 'table-index.beta.xml'))
        assertTrue(betaTables.table.any { it.@name.text() == 'secret' })
        assertFalse(betaTables.table.any { it.@name.text() == 'dest' })
        def procedures = new XmlSlurper().parse(new File(output, 'procedure.alpha.xml'))
        assertEquals(['loader.first', 'loader.second', 'other.second'],
                procedures.'**'.findAll { it.name() == 'procedure' && it.parent().name() == 'procedures' }.collect { it.@name.text() })
    }

    private File prepareInputs() {
        def inputs = new File(tempDir, 'observations')
        inputs.mkdirs()
        inputs
    }

    private static void write(File root, String path, String content) {
        def file = new File(root, path)
        file.parentFile.mkdirs()
        file.text = content
    }

    private File runIndex(File inputs) {
        def configuration = new File(tempDir, 'index-sources.xml')
        def xslRoot = new File('pipeline/2.observe/src/main/xsl/sql').absoluteFile
        def xmlRoot = new File('pipeline/2.observe/src/main/xml').absoluteFile
        configuration.withWriter('UTF-8') { writer ->
            def builder = new MarkupBuilder(writer)
            builder.sources {
                ['a', 'b', 'c'].each { key ->
                    source(key: key,
                            tableIndex: new File(xslRoot, 'table-procedure-indexer.xsl').toURI(),
                            procedureIndex: new File(xslRoot, 'index-procedures.xsl').toURI(),
                            callTree: new File(xslRoot, 'call-tree-indexer.xsl').toURI(),
                            tableSeed: new File(xmlRoot, 'table-index.xml').toURI(),
                            procedureSeed: new File(xmlRoot, 'procedure-index.xml').toURI(),
                            callTreeSeed: new File(xmlRoot, 'call-tree.xml').toURI())
                }
            }
        }
        def output = new File(tempDir, 'index')
        output.mkdirs()
        def stylesheet = new File('pipeline/5.merge/src/main/xsl/sql-indexes.xsl')
        def transformer = new TransformerFactoryImpl().newTransformer(new StreamSource(stylesheet))
        transformer.setParameter('input-uri', "${inputs.toURI()}?select=*.xml;recurse=yes;on-error=ignore")
        transformer.setParameter('collection-base-uri', inputs.toURI().toString())
        transformer.setParameter('configuration-uri', configuration.toURI().toString())
        transformer.setParameter('select-pattern', '*.xml')
        transformer.transform(new StreamSource(new StringReader('<seed/>')), new StreamResult(new File(output, 'manifest.xml')))
        output
    }
}
