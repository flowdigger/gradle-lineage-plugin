package org.flowdigger.gradle.lineage

import groovy.xml.XmlSlurper
import net.sf.saxon.TransformerFactoryImpl
import org.junit.jupiter.api.Test

import javax.xml.transform.TransformerException
import javax.xml.transform.stream.StreamResult
import javax.xml.transform.stream.StreamSource

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertThrows
import static org.junit.jupiter.api.Assertions.assertTrue

class ArchimateConversionTest {
    @Test
    void "converts architecture elements, metadata, relationships and embedded XML without layout"() {
        def input = '''\
<model xmlns="http://www.opengroup.org/xsd/archimate/3.0/"
       xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
  <elements>
    <element identifier="app-1" xsi:type="ApplicationComponent">
      <name>Importer</name>
      <documentation>before ```xml&lt;app&gt;&lt;database name="alpha"/&gt;&lt;/app&gt;``` after</documentation>
      <properties><property propertyDefinitionRef="p1"><value>blue</value></property></properties>
    </element>
    <element identifier="data-1" xsi:type="DataObject"><name>Record</name></element>
  </elements>
  <relationships>
    <relationship identifier="r1" xsi:type="Access" source="app-1" target="data-1"/>
    <relationship identifier="r2" xsi:type="Association" source="app-1" target="data-1"/>
  </relationships>
  <propertyDefinitions><propertyDefinition identifier="p1"><name>team</name></propertyDefinition></propertyDefinitions>
  <diagrams><view><node elementRef="app-1" x="10" y="20"/></view></diagrams>
</model>
'''

        def output = transform(input)
        def model = new XmlSlurper().parseText(output)
        def app = model.'applicationcomponent-group'.applicationcomponent[0]
        assertEquals('Importer', app.@name.text())
        assertEquals('blue', app.properties.property.find { it.@key.text() == 'team' }.text())
        assertEquals('alpha', app.app.database.@name.text())
        assertEquals('data-1', app.outgoing.relation.@target.text())
        assertEquals('access,association', app.outgoing.relation.@xtype.text())
        assertFalse(output.contains('elementRef'))
        assertFalse(output.contains(' x="10"'))
    }

    @Test
    void "reports malformed embedded XML with element identity"() {
        def input = '''\
<model xmlns="http://www.opengroup.org/xsd/archimate/3.0/"
       xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
  <elements><element identifier="bad-1" xsi:type="ApplicationComponent">
    <name>Broken App</name><documentation>```xml&lt;app&gt;&lt;/wrong&gt;```</documentation>
  </element></elements>
</model>
'''
        def error = assertThrows(TransformerException) { transform(input) }
        def messages = []
        for (def cause = error; cause != null; cause = cause.cause) messages << cause.message
        assertTrue(messages.join(' ').contains('Broken App (bad-1)'))
        assertTrue(messages.join(' ').contains('Malformed embedded XML'))
    }

    private static String transform(String input) {
        def stylesheet = new File('pipeline/6.stitch/src/main/xsl/archi2model.xsl')
        def transformer = new TransformerFactoryImpl().newTransformer(new StreamSource(stylesheet))
        def output = new StringWriter()
        transformer.transform(new StreamSource(new StringReader(input)), new StreamResult(output))
        output.toString()
    }
}
