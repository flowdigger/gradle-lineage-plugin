package org.flowdigger.gradle.lineage

import groovy.xml.XmlSlurper
import net.sf.saxon.TransformerFactoryImpl
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import javax.xml.transform.stream.StreamResult
import javax.xml.transform.stream.StreamSource

import static org.junit.jupiter.api.Assertions.assertEquals

class DirectFlowCollectionTest {
    @TempDir
    File tempDir

    @Test
    void "collects source catalogs and preserves evidence from duplicate flows"() {
        def sqlDir = new File(tempDir, 'sql')
        def javaDir = new File(tempDir, 'java')
        sqlDir.mkdirs()
        javaDir.mkdirs()
        new File(sqlDir, 'first.xml').text = '''
<direct-flows-catalog><direct-flow id="flow-1" source="a" target="b" operation="read"
    derivation-rule="test" resolution-status="PROVEN"><evidence ref="first"/></direct-flow></direct-flows-catalog>
'''
        new File(javaDir, 'second.xml').text = '''
<direct-flows><direct-flow id="flow-1" source="a" target="b" operation="read"
    derivation-rule="test" resolution-status="PROVEN"><evidence ref="second"/></direct-flow></direct-flows>
'''
        def factory = new TransformerFactoryImpl()
        def stylesheet = new File('pipeline/4.validate-direct-flow/src/main/xsl/collect-direct-flows.xsl')
        def transformer = factory.newTransformer(new StreamSource(stylesheet))
        transformer.setParameter('sql-uri', "${sqlDir.toURI()}?select=*.xml;recurse=yes")
        transformer.setParameter('java-uri', "${javaDir.toURI()}?select=*.xml;recurse=yes")
        def result = new StringWriter()
        transformer.transform(new StreamSource(new StringReader('<seed/>')), new StreamResult(result))

        def flows = new XmlSlurper().parseText(result.toString()).'direct-flow'
        assertEquals(1, flows.size())
        assertEquals(['first', 'second'], flows[0].evidence.collect { it.@ref.text() })
    }
}
