package org.flowdigger.gradle.lineage

import groovy.xml.XmlSlurper
import net.sf.saxon.TransformerFactoryImpl
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import javax.xml.transform.TransformerException
import javax.xml.transform.stream.StreamResult
import javax.xml.transform.stream.StreamSource

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertThrows
import static org.junit.jupiter.api.Assertions.assertTrue

class JavaFlowCatalogTest {
    private static final String MERGE = 'pipeline/3.direct-flow/src/main/xsl/java-flow-catalog-merge.xsl'
    private static final String BUILT_IN = 'pipeline/3.direct-flow/src/main/xml/java/flow-catalog.xml'
    private static final String JAVA = 'pipeline/3.direct-flow/src/main/xsl/direct-flow-java-merged.xsl'

    @TempDir
    File tempDir

    @Test
    void "built-in catalog is valid and normalized"() {
        def rules = parse(merge()).rule
        def update = rules.find { it.@id.text() == 'spring.jdbc.update' }
        assertEquals('org.springframework.jdbc.core.JdbcTemplate', update.@owner.text())
        assertEquals('update', update.@names.text())
        assertEquals('1', update.@'min-args'.text())
        assertEquals('-1', update.@'max-args'.text())
        assertEquals('built-in', update.@origin.text())
        def toString = rules.find { it.@id.text() == 'jdk.string-builder.to-string' }
        assertEquals('0', toString.@'max-args'.text())
        assertTrue(rules.any { it.@role.text() == 'entry' && it.@annotation.text().endsWith('PostMapping') })
    }

    @Test
    void "consumer rule with same id replaces built-in and new rules merge"() {
        def consumer = catalog('''
            <rule id="spring.jdbc.update" role="sql-carrier" method="org.springframework.jdbc.core.JdbcTemplate.update(java.lang.String,*)"
                  sql-arg="0" bind-args="1..*" bind-style="positional"/>
            <rule id="acme.audit" role="sink" method="com.acme.Audit.record(*)"/>''')
        def rules = parse(merge(consumer)).rule
        assertEquals(consumer.toURI().toString(), rules.find { it.@id.text() == 'spring.jdbc.update' }.@origin.text())
        assertEquals(1, rules.findAll { it.@id.text() == 'spring.jdbc.update' }.size())
        assertEquals('com.acme.Audit', rules.find { it.@id.text() == 'acme.audit' }.@owner.text())
    }

    @Test
    void "rejects duplicate ids, unknown roles and equal priority ambiguity"() {
        def duplicate = catalog('''
            <rule id="a" role="ignore" method="x.Y.z()"/>
            <rule id="a" role="ignore" method="x.Y.w()"/>''')
        assertTrue(failure(duplicate).contains("duplicate rule id 'a'"))
        assertTrue(failure(catalog('<rule id="b" role="magic" method="x.Y.z()"/>')).contains("unknown role 'magic'"))
        assertTrue(failure(catalog('<rule id="c" role="sink" method="not a method"/>')).contains('malformed method'))
        def ambiguous = catalog('<rule id="acme.trim" role="ignore" method="java.lang.String.trim()"/>')
        assertTrue(failure(ambiguous).contains("'acme.trim'"))
        def prioritized = catalog('<rule id="acme.trim" role="ignore" method="java.lang.String.trim()" priority="10"/>')
        assertEquals('10', parse(merge(prioritized)).rule.find { it.@id.text() == 'acme.trim' }.@priority.text())
    }

    @Test
    void "assigns components by longest package prefix"() {
        def xml = '''
<flow-graph-merged>
  <edges><edge kind="method-call" source="demo.batch.Job" target="demo.Repo" method="save" via="repo"/></edges>
  <methods>
    <method id="demo.batch.Job#run()" owner="demo.batch.Job" name="run" source="Job.java" line="2:4"
            return-id="java|demo.batch.Job#run()|return" owned="true">
      <parameters/>
      <value-flows><value-flow source="java|demo.batch.Job|field|this|a" target="java|demo.batch.Job#run()|return"
                               kind="return" line="3:8" resolution-status="PROVEN"/></value-flows>
      <calls/>
    </method>
    <method id="demo.Api#get()" owner="demo.Api" name="get" source="Api.java" line="2:4"
            return-id="java|demo.Api#get()|return" owned="true">
      <parameters/>
      <value-flows><value-flow source="java|demo.Api|field|this|a" target="java|demo.Api#get()|return"
                               kind="return" line="3:8" resolution-status="PROVEN"/></value-flows>
      <calls/>
    </method>
  </methods>
</flow-graph-merged>'''
        def flows = parse(transform(JAVA, xml, [component: 'app', 'package-components': 'demo=app-core;demo.batch=app-batch'])).'direct-flow'
        assertEquals('app-batch', flows.find { it.@operation.text() == 'invokes' }.@component.text())
        assertEquals('app-batch', flows.find { it.@source.text().contains('demo.batch.Job') && it.@operation.text() == 'return' }.@component.text())
        assertEquals('app-core', flows.find { it.@source.text().contains('demo.Api') }.@component.text())
        def plain = parse(transform(JAVA, xml)).'direct-flow'
        assertTrue(plain.every { it.@component.text() == '' })
    }

    private File catalog(String rules) {
        def file = File.createTempFile('catalog', '.xml', tempDir)
        file.text = "<flow-catalog>${rules}</flow-catalog>"
        file
    }

    private String merge(File... catalogs) {
        transform(MERGE, new File(BUILT_IN).text, ['catalog-uris': catalogs.collect { it.toURI().toString() }.join(' ')])
    }

    private String failure(File catalog) {
        def error = assertThrows(TransformerException) { merge(catalog) }
        def messages = []
        for (Throwable t = error; t != null; t = t.cause) {
            messages << t.message
        }
        messages.join('\n')
    }

    private static def parse(String xml) {
        new XmlSlurper().parseText(xml)
    }

    private static String transform(String stylesheet, String input, Map<String, String> params = [:]) {
        def transformer = new TransformerFactoryImpl().newTransformer(new StreamSource(new File(stylesheet)))
        params.each { key, value -> transformer.setParameter(key, value) }
        def result = new StringWriter()
        transformer.transform(new StreamSource(new StringReader(input), 'file:/tmp/catalog/input.xml'), new StreamResult(result))
        result.toString()
    }
}
