package org.flowdigger.gradle.lineage

import groovy.xml.XmlSlurper
import net.sf.saxon.TransformerFactoryImpl
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import javax.xml.transform.stream.StreamResult
import javax.xml.transform.stream.StreamSource
import java.nio.file.Files
import java.nio.file.Path

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertTrue

class JavaCatalogDeriveTest {
    private static final String OBSERVE = 'pipeline/2.observe/src/main/xsl/java/javaflow-extract.xsl'
    private static final String MERGE = 'pipeline/3.direct-flow/src/main/xsl/javaflow-merge.xsl'
    private static final String CATALOG_MERGE = 'pipeline/3.direct-flow/src/main/xsl/java-flow-catalog-merge.xsl'
    private static final String BUILT_IN = 'pipeline/3.direct-flow/src/main/xml/java/flow-catalog.xml'
    private static final String DIRECT = 'pipeline/3.direct-flow/src/main/xsl/direct-flow-java-merged.xsl'
    private static final String DERIVE = 'pipeline/3.direct-flow/src/main/xsl/java-values-direct-flow.xsl'
    private static final String SQL = 'pipeline/3.direct-flow/src/main/xsl/direct-flow-sql.xsl'
    private static final String FIXTURES = 'src/test/resources/java-ast/intake'
    private static final String PKG = 'name.jurgenei.example.lineage'

    @TempDir
    static Path tempDir
    static def flows
    static def diagnostics

    @BeforeAll
    static void derive() {
        def observed = Files.createDirectories(tempDir.resolve('observe'))
        new File(FIXTURES).listFiles().findAll { it.name.endsWith('.xml') }.each {
            Files.writeString(observed.resolve(it.name.replace('.xml', '.xir')),
                    transform(OBSERVE, it.text, ['source-key': 'app']))
        }
        def catalog = tempDir.resolve('flow-catalog.xml')
        Files.writeString(catalog, transform(CATALOG_MERGE, new File(BUILT_IN).text, [:], new File(BUILT_IN).toURI().toString()))
        def merged = transform(MERGE, '<root/>', ['input-uri': observed.toUri().toString()])
        def direct = new XmlSlurper().parseText(transform(DIRECT, merged, [
                'flow-catalog-uri': catalog.toUri().toString(), 'system-id': 'example', 'default-schema': 'dsa']))
        flows = direct.'direct-flow'
        diagnostics = direct.diagnostic
    }

    @Test
    void "binds constant insert placeholders to columns and contains them in the table"() {
        def name = flows.find { it.@operation.text() == 'sql-insert' && it.@source.text().endsWith('|param|2|customerName') }
        assertEquals('dsa.raw_customer.customer_name', name.@target.text())
        assertEquals('urn:fd:column:example:dsa:raw_customer.customer_name', name.@'target-ref'.text())
        assertEquals('spring.jdbc.update', name.@'catalog-rule'.text())
        assertEquals('column', name.@precision.text())
        def contained = flows.find { it.@operation.text() == 'contained-in' && it.@source.text() == 'dsa.raw_customer.customer_name' }
        assertEquals('dsa.raw_customer', contained.@target.text())
        assertEquals('urn:fd:table:example:dsa:raw_customer', contained.@'target-ref'.text())
        assertEquals('coarse', contained.@precision.text())
    }

    @Test
    void "derives routine calls from anonymous blocks with sql compatible routine refs"() {
        def call = flows.find { it.@operation.text() == 'proc-call' }
        assertEquals("java|${PKG}.LineageLoaderRepository#loadCustomerLineage()".toString(), call.@source.text())
        assertEquals('dsa.load_customer_lineage', call.@target.text())
        assertEquals('call', call.@kind.text())
        assertEquals('urn:fd:routine:example:dsa:load_customer_lineage', call.@'target-ref'.text())

        def sql = new XmlSlurper().parseText(transform(SQL, '''
<lineage schema="dsa" source-set="sql" source="load.sql">
  <procedure name="load_customer_lineage" schema="dsa">
    <insert line="4"><to name="valid_customer"/><from name="raw_customer"/></insert>
  </procedure>
</lineage>''', ['system-id': 'example']))
        assertEquals(call.@'target-ref'.text(), sql.'direct-flow'[0].@'routine-ref'.text())
    }

    @Test
    void "emits entries passthroughs record field access and method invocations"() {
        def entry = flows.find { it.@operation.text() == 'entry' && it.@target.text().contains('|param|1|intake') }
        assertEquals('entry|http|POST /customers', entry.@source.text())
        assertEquals('urn:fd:entry:example:http:POST%20/customers', entry.@'source-ref'.text())
        assertEquals('spring.web.post', entry.@'catalog-rule'.text())
        assertEquals('DECLARED', entry.@'resolution-status'.text())
        assertTrue(flows.any { it.@operation.text() == 'entry' && it.@kind.text() == 'call' })

        def trim = flows.find { it.@operation.text() == 'passthrough' }
        assertEquals('jdk.string.transform', trim.@'catalog-rule'.text())
        assertTrue(flows.any { it.@operation.text() == 'return' && it.@target.text() == trim.@source.text() &&
                it.@source.text() == "java|${PKG}.intake.CustomerIntake#customerName()|return".toString() })
        assertTrue(flows.any { it.@operation.text() == 'receiver-field' &&
                it.@target.text() == "java|${PKG}.intake.CustomerIntake|field|this|customerName".toString() })
        assertTrue(flows.any { it.@operation.text() == 'invokes-method' &&
                it.@target.text() == "java|${PKG}.LineageLoaderService#runLoad()".toString() })
        assertFalse(flows.any { it.@target.text().contains('__unresolved__') && it.@target.text().endsWith('|trim') })
        assertEquals(flows.size(), flows.collect { it.@id.text() }.unique().size())
    }

    @Test
    void "reports unmodeled external calls"() {
        assertTrue(diagnostics.any { it.@code.text() == 'unmodeled-call' &&
                it.@call.text() == 'org.springframework.boot.SpringApplication.run/2' })
    }

    @Test
    void "analyzes dml statements"() {
        def analyzer = """
<xsl:stylesheet version="3.0" xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:jv="urn:java-value-flow">
  <xsl:import href="${new File(DERIVE).toURI()}"/>
  <xsl:template match="/">
    <out><xsl:for-each select="sql/s">
      <xsl:variable name="m" select="jv:sql(string(.))"/>
      <r op="{\$m?op}" tables="{\$m?tables}" placeholders="{string-join(\$m?placeholders, ',')}" routine="{\$m?routine}"/>
    </xsl:for-each></out>
  </xsl:template>
</xsl:stylesheet>"""
        def input = '''<sql>
  <s>insert into dsa.raw_customer (customer_id, customer_name) values (?, upper(?))</s>
  <s>update raw_customer c set customer_name = ?, city = 'x', annual_revenue = ? where customer_id = ?</s>
  <s>merge into valid_customer v using raw_customer r on (v.id = r.id) when matched then update set name = ?</s>
  <s>delete from raw_customer where customer_id = ?</s>
  <s>select c.name from raw_customer c join valid_customer v on v.id = c.id where c.id = ?</s>
  <s>{call pkg_cust.load(?, ?)}</s>
  <s>begin load_customer_lineage(p_id => 1); end;</s>
  <s>truncate table raw_customer</s>
</sql>'''
        def factory = new TransformerFactoryImpl()
        def transformer = factory.newTransformer(new StreamSource(new StringReader(analyzer), new File(DERIVE).toURI().resolve('analyzer-test.xsl').toString()))
        def writer = new StringWriter()
        transformer.transform(new StreamSource(new StringReader(input)), new StreamResult(writer))
        def r = new XmlSlurper().parseText(writer.toString()).r
        assertEquals(['insert', 'dsa.raw_customer', 'customer_id,customer_name'], [r[0].@op, r[0].@tables, r[0].@placeholders]*.text())
        assertEquals(['update', 'raw_customer', 'customer_name,annual_revenue,'], [r[1].@op, r[1].@tables, r[1].@placeholders]*.text())
        assertEquals(['merge', 'valid_customer'], [r[2].@op, r[2].@tables]*.text())
        assertEquals(['delete', 'raw_customer', ''], [r[3].@op, r[3].@tables, r[3].@placeholders]*.text())
        assertEquals(['select', 'raw_customer valid_customer'], [r[4].@op, r[4].@tables]*.text())
        assertEquals(['routine', 'pkg_cust.load'], [r[5].@op, r[5].@routine]*.text())
        assertEquals(['routine', 'load_customer_lineage'], [r[6].@op, r[6].@routine]*.text())
        assertEquals('unknown', r[7].@op.text())
    }

    private static String transform(String stylesheet, String input, Map<String, String> params = [:],
                                     String systemId = new File(FIXTURES).toURI().toString() + 'x.xml') {
        def factory = new TransformerFactoryImpl()
        def transformer = factory.newTransformer(new StreamSource(new File(stylesheet)))
        params.each { k, v -> transformer.setParameter(k, v) }
        def writer = new StringWriter()
        transformer.transform(new StreamSource(new StringReader(input), systemId), new StreamResult(writer))
        writer.toString()
    }
}
