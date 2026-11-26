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
        assertTrue(error.message.contains('a/one.xml'))
        assertTrue(error.message.contains('b/two.xml'))
    }

    @Test
    void "indexes only alphabetically selected definitions"() {
        def inputs = prepareInputs()
        write(inputs, 'a/one.xml', '''
<lineage schema="alpha" source-set="a">
  <procedure name="p"><call schema="alpha" procedure="old_leaf"/><insert><to name="old"/><from name="old_input"/></insert></procedure>
  <procedure name="old_leaf"/>
</lineage>''')
        write(inputs, 'b/two.xml', '''
<lineage schema="alpha" source-set="b">
  <procedure name="p"><call schema="alpha" procedure="new_leaf"/><insert><to name="new"/><from name="new_input"/></insert></procedure>
  <procedure name="new_leaf"/>
</lineage>''')
        def selection = new File(tempDir, 'selection.xml')
        def selector = new TransformerFactoryImpl().newTransformer(new StreamSource(
                new File('pipeline/2.observe/src/main/xsl/sql/select-definitions.xsl')))
        selector.setParameter('input-uri', "${inputs.toURI()}?select=*.xml;recurse=yes;on-error=ignore")
        selector.setParameter('root-uri', inputs.toURI().toString())
        selector.transform(new StreamSource(new StringReader('<seed/>')), new StreamResult(selection))
        def selected = new File(tempDir, 'selected')
        ['a/one.xml', 'b/two.xml'].each { path ->
            def key = path.substring(0, 1)
            def filter = new TransformerFactoryImpl().newTransformer(new StreamSource(
                    new File('pipeline/2.observe/src/main/xsl/sql/filter-definitions.xsl')))
            filter.setParameter('source-key', key)
            filter.setParameter('source-root-uri', new File(inputs, key).toURI().toString())
            filter.setParameter('selection-uri', selection.toURI().toString())
            def out = new File(selected, path)
            out.parentFile.mkdirs()
            filter.transform(new StreamSource(new File(inputs, path)), new StreamResult(out))
        }
        def output = runIndex(selected)
        def tree = new XmlSlurper().parse(new File(output, 'call-tree.alpha.xml'))
        def p = tree.'**'.find { it.name() == 'call' && it.@name.text() == 'p' }
        assertEquals(['new_leaf'], p.call.collect { it.@name.text() })
        def tables = new XmlSlurper().parse(new File(output, 'table-index.alpha.xml'))
        assertFalse(tables.table.any { it.@name.text() == 'old' })
        assertTrue(tables.table.find { it.@name.text() == 'new' }.procedure.any { it.@name.text() == 'p' })
        def procedures = new XmlSlurper().parse(new File(output, 'procedure.alpha.xml'))
        def indexed = procedures.'**'.find { it.name() == 'procedure' && it.parent().name() == 'procedures' && it.@name.text() == 'p' }
        assertEquals(['new'], indexed.'**'.findAll { it.name() == 'to' }.collect { it.@name.text() })
        assertEquals(['new_leaf'], indexed.calls.call.collect { it.@procedure.text() })
        assertEquals('b', indexed.@'source-set'.text())
    }

    @Test
    void "merges overload lineage while retaining signature conflict checks"() {
        def inputs = prepareInputs()
        write(inputs, 'a/overloads.xml', '''
<lineage schema="alpha" source-set="a">
  <procedure name="caller"><call schema="alpha" procedure="pkg.p"/></procedure>
  <package name="pkg">
    <procedure name="pkg.p" signature="(number)"><call schema="alpha" procedure="leaf1"/>
      <insert><to name="dest1"/><from name="src1"/></insert></procedure>
    <procedure name="pkg.p" signature="(varchar2)"><call schema="alpha" procedure="leaf2"/>
      <insert><to name="dest2"/><from name="src2"/></insert></procedure>
  </package>
  <procedure name="leaf1"/><procedure name="leaf2"/>
</lineage>''')
        def output = runIndex(inputs)
        def tree = new XmlSlurper().parse(new File(output, 'call-tree.alpha.xml'))
        def overloaded = tree.'**'.find { it.name() == 'call' && it.@name.text() == 'pkg.p' }
        assertEquals('APPROXIMATE', overloaded.@'resolution-status'.text())
        assertEquals(['leaf1', 'leaf2'], overloaded.call.collect { it.@name.text() }.sort())
        def tables = new XmlSlurper().parse(new File(output, 'table-index.alpha.xml'))
        assertTrue(tables.table.find { it.@name.text() == 'dest1' }.procedure.any { it.@name.text() == 'pkg.p' })
        assertTrue(tables.table.find { it.@name.text() == 'dest2' }.procedure.any { it.@name.text() == 'pkg.p' })
        def procedures = new XmlSlurper().parse(new File(output, 'procedure.alpha.xml'))
        def pkg = procedures.'**'.find {
            it.name() == 'procedure' && it.parent().name() == 'procedures' && it.@name.text() == 'pkg.p'
        }
        assertEquals(['dest1', 'dest2'], pkg.'**'.findAll { it.name() == 'to' }.collect { it.@name.text() }.sort())
        assertEquals(['leaf1', 'leaf2'], pkg.calls.call.collect { it.@procedure.text() }.sort())

        write(inputs, 'b/conflict.xml', '<lineage schema="alpha" source-set="b"><procedure name="pkg.p" signature="(number)"><insert><to name="different"/></insert></procedure></lineage>')
        def error = assertThrows(TransformerException) { runIndex(inputs) }
        assertTrue(error.message.contains('signature (number)'))
    }

    @Test
    void "rejects mixed known and unknown overload signatures"() {
        def inputs = prepareInputs()
        write(inputs, 'a/one.xml', '<lineage schema="alpha" source-set="a"><procedure name="p" signature="(number)"/></lineage>')
        write(inputs, 'b/two.xml', '<lineage schema="alpha" source-set="b"><procedure name="p"/></lineage>')
        def error = assertThrows(TransformerException) { runIndex(inputs) }
        assertTrue(error.message.contains('missing overload signature'))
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
