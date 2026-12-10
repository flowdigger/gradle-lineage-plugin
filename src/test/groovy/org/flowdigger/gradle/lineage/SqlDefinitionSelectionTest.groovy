package org.flowdigger.gradle.lineage

import groovy.xml.XmlSlurper
import groovy.xml.XmlUtil
import net.sf.saxon.TransformerFactoryImpl
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import javax.xml.transform.stream.StreamResult
import javax.xml.transform.stream.StreamSource

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertTrue

class SqlDefinitionSelectionTest {
    @TempDir
    File tempDir
    final List<String> warnings = []

    @Test
    void "selects last alphabetical file and last definition while retaining overloads"() {
        def root = new File(tempDir, 'observations')
        write(root, 'b/z.xml', '''
<lineage schema="alpha" source-set="b"><package name="pkg">
  <procedure schema="alpha" name="pkg.p" signature="(number)"><insert><to name="winner"/></insert></procedure>
  <procedure schema="alpha" name="pkg.p" signature="(varchar2)"><insert><to name="overload"/></insert></procedure>
</package><view schema="alpha" name="v"><from name="old"/></view>
<view schema="alpha" name="v"><from name="new"/></view></lineage>''')
        write(root, 'a/a.xml', '''
<lineage schema="alpha" source-set="a">
  <procedure schema="alpha" name="pkg.p" signature="(number)"><insert><to name="loser"/></insert></procedure>
  <procedure schema="beta" name="pkg.p" signature="(number)"><insert><to name="separate"/></insert></procedure>
  <view schema="alpha" name="v"><from name="earlier"/></view>
</lineage>''')
        def selection = select(root)
        def discarded = new XmlSlurper().parse(selection).discard.collect {
            [it.@path.text(), it.@ordinal.text()]
        }
        assertTrue(discarded.contains(['a/a.xml', '1']))
        assertTrue(discarded.contains(['a/a.xml', '3']))
        assertTrue(discarded.contains(['b/z.xml', '3']))
        assertEquals(3, discarded.size())
        assertTrue(warnings.any { it.contains('alpha|procedure|pkg.p') &&
                it.contains('keeping b/z.xml#1') && it.contains('ignoring a/a.xml#1') })
        def first = filter(root, selection, 'a/a.xml')
        def last = filter(root, selection, 'b/z.xml')
        assertEquals(['beta'], first.procedure.collect { it.@schema.text() })
        assertEquals(['winner', 'overload'], last.package.procedure.insert.to.collect { it.@name.text() })
        assertEquals(['new'], last.view.from.collect { it.@name.text() })
    }

    @Test
    void "discarded definitions produce no direct flows and winners can change"() {
        def root = new File(tempDir, 'observations')
        write(root, 'a/one.xml', '''
<lineage schema="alpha" source-set="a" source="one.sql">
  <procedure name="p"><insert><to name="old"/><from name="input"/></insert></procedure>
</lineage>''')
        write(root, 'b/two.xml', '''
<lineage schema="alpha" source-set="b" source="two.sql">
  <procedure name="p"><insert><to name="new"/><from name="input"/></insert></procedure>
</lineage>''')
        def selection = select(root)
        assertEquals([], directFlows(filter(root, selection, 'a/one.xml')))
        assertEquals(['alpha.new'], directFlows(filter(root, selection, 'b/two.xml')))
        assertTrue(new File(root, 'b/two.xml').delete())
        selection = select(root)
        assertEquals(['alpha.old'], directFlows(filter(root, selection, 'a/one.xml')))
    }

    @Test
    void "keeps all overloads from last file when signatures are mixed"() {
        def root = new File(tempDir, 'observations')
        write(root, 'a/one.xml', '<lineage schema="alpha" source-set="a"><procedure name="p"/></lineage>')
        write(root, 'b/two.xml', '''
<lineage schema="alpha" source-set="b">
  <procedure name="p" signature="(number)"/><procedure name="p" signature="(varchar2)"/>
</lineage>''')
        def selection = select(root)
        assertEquals(0, filter(root, selection, 'a/one.xml').procedure.size())
        assertEquals(['(number)', '(varchar2)'], filter(root, selection, 'b/two.xml').procedure.collect { it.@signature.text() })
    }

    @Test
    void "uses last signature kind within same file"() {
        def root = new File(tempDir, 'observations')
        write(root, 'a/one.xml', '''
<lineage schema="alpha" source-set="a">
  <procedure name="p" signature="(number)"/><procedure name="p"/>
</lineage>''')
        def selection = select(root)
        def procedures = filter(root, selection, 'a/one.xml').procedure
        assertEquals(1, procedures.size())
        assertEquals('', procedures.@signature.text())
        assertTrue(warnings.any { it.contains('missing signature') && it.contains('ignoring a/one.xml#1') })
    }

    @Test
    void "strips only opted in container indentation and preserves leaf whitespace"() {
        def root = new File(tempDir, 'observations')
        write(root, 'a/one.xml', '''
<lineage schema="alpha">
  <procedure name="p">
    <label xml:space="preserve"> before <b/> after </label>
    <leaf xml:space="preserve"> </leaf>
  </procedure>
</lineage>''')
        def selection = select(root)
        ['false', 'true'].each { strip ->
            def transform = new TransformerFactoryImpl().newTransformer(new StreamSource(
                    new File('pipeline/2.observe/src/main/xsl/sql/filter-definitions.xsl')))
            transform.setParameter('selection-uri', selection.toURI().toString())
            transform.setParameter('source-key', 'a')
            transform.setParameter('source-root-uri', new File(root, 'a').toURI().toString())
            transform.setParameter('strip-observation-indentation', strip)
            transform.setOutputProperty('indent', 'no')
            def result = new StringWriter()
            transform.transform(new StreamSource(new File(root, 'a/one.xml')), new StreamResult(result))
            def document = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(
                    new ByteArrayInputStream(result.toString().getBytes('UTF-8')))
            def xpath = javax.xml.xpath.XPathFactory.newInstance().newXPath()
            assertEquals(strip == 'true' ? '0' : '2', xpath.evaluate('count(/lineage/text())', document))
            assertEquals(strip == 'true' ? '0' : '3', xpath.evaluate('count(/lineage/procedure/text())', document))
            assertEquals(' before  after ', xpath.evaluate('string(//label)', document))
            assertEquals(' ', xpath.evaluate('string(//leaf)', document))
        }
    }

    private File select(File root) {
        def selection = new File(tempDir, 'selection.xml')
        def transform = new TransformerFactoryImpl().newTransformer(new StreamSource(
                new File('pipeline/2.observe/src/main/xsl/sql/select-definitions.xsl')))
        transform.underlyingController.setMessageHandler({ message -> warnings << message.content.stringValue } as java.util.function.Consumer)
        transform.setParameter('input-uri', "${root.toURI()}?select=*.xml;recurse=yes;on-error=ignore")
        transform.setParameter('root-uri', root.toURI().toString())
        transform.transform(new StreamSource(new StringReader('<seed/>')), new StreamResult(selection))
        selection
    }

    private static def filter(File root, File selection, String path) {
        def transform = new TransformerFactoryImpl().newTransformer(new StreamSource(
                new File('pipeline/2.observe/src/main/xsl/sql/filter-definitions.xsl')))
        def key = path.substring(0, path.indexOf('/'))
        transform.setParameter('selection-uri', selection.toURI().toString())
        transform.setParameter('source-key', key)
        transform.setParameter('source-root-uri', new File(root, key).toURI().toString())
        def result = new StringWriter()
        transform.transform(new StreamSource(new File(root, path)), new StreamResult(result))
        new XmlSlurper().parseText(result.toString())
    }

    private static List<String> directFlows(def observation) {
        def transform = new TransformerFactoryImpl().newTransformer(new StreamSource(
                new File('pipeline/3.direct-flow/src/main/xsl/direct-flow-sql.xsl')))
        def result = new StringWriter()
        transform.transform(new StreamSource(new StringReader(XmlUtil.serialize(observation))), new StreamResult(result))
        new XmlSlurper().parseText(result.toString()).'direct-flow'.collect { it.@target.text() }
    }

    private static void write(File root, String path, String content) {
        def file = new File(root, path)
        file.parentFile.mkdirs()
        file.text = content
    }
}
