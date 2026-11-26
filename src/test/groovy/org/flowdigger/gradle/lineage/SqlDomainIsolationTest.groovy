package org.flowdigger.gradle.lineage

import groovy.xml.XmlSlurper
import groovy.json.JsonOutput
import net.sf.saxon.TransformerFactoryImpl
import org.junit.jupiter.api.Test

import javax.xml.transform.TransformerException
import javax.xml.transform.stream.StreamResult
import javax.xml.transform.stream.StreamSource

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertThrows
import static org.junit.jupiter.api.Assertions.assertTrue

class SqlDomainIsolationTest {
    @Test
    void "defaults to identity mapping when aliases are not supplied"() {
        def result = transform('pipeline/2.observe/src/main/xsl/sql/normalize-domain.xsl',
                '<lineage><procedure name="ALPHA.load"/></lineage>', ['schema-names': 'alpha'])
        def doc = new XmlSlurper().parseText(result)
        assertEquals('alpha', doc.procedure.@schema.text())
        assertEquals('load', doc.procedure.@name.text())
    }

    @Test
    void "normalizes physical aliases across definitions references and calls"() {
        def aliases = [vortex_dsa1_owner: 'dsa', vortex_dsa2_owner: 'dsa', vortex_buss_owner: 'buss']
        def normalized = normalize('''
<lineage schema="VORTEX_DSA1_OWNER" source="load.sql">
  <package name="VORTEX_DSA1_OWNER.loader">
    <procedure name="first">
      <insert line="3"><to name="VORTEX_DSA1_OWNER.result"/><from name="VORTEX_DSA2_OWNER.input"/><from name="VORTEX_BUSS_OWNER.secret"/></insert>
      <call schema="VORTEX_DSA2_OWNER" procedure="local"/>
      <call schema="VORTEX_DSA1_OWNER.loader" procedure="second"/>
      <call schema="VORTEX_BUSS_OWNER" procedure="foreign"/>
    </procedure>
    <procedure name="second"/>
  </package>
  <view name="VORTEX_DSA2_OWNER.view1"><from name="VORTEX_DSA1_OWNER.input"/></view>
</lineage>
''', 'file:/sources/dsa/procedures/load.xir', 'dsa|buss', aliases)
        def doc = new XmlSlurper().parseText(normalized)
        assertEquals('dsa', doc.@schema.text())
        assertEquals('loader.first', doc.package.procedure[0].@name.text())
        assertEquals('dsa', doc.package.procedure[0].@schema.text())
        assertEquals('result', doc.package.procedure[0].insert.to.@name.text())
        assertEquals('input', doc.package.procedure[0].insert.from.@name.text())
        assertEquals(['local', 'loader.second'], doc.package.procedure[0].call.collect { it.@procedure.text() })
        assertTrue(doc.package.procedure[0].call.every { it.@schema.text() == 'dsa' })
        assertEquals('view1', doc.view.@name.text())
        assertEquals(['cross-domain-reference', 'cross-domain-call'],
                doc.'**'.findAll { it.name() == 'diagnostic' }.collect { it.@kind.text() })
        def flows = new XmlSlurper().parseText(transform('pipeline/3.direct-flow/src/main/xsl/direct-flow-sql.xsl', normalized)).'direct-flow'
        assertEquals(['dsa.input', 'dsa.input'], flows.collect { it.@source.text() })
        assertEquals(['dsa.result', 'dsa.view1'], flows.collect { it.@target.text() })
    }

    @Test
    void "uses canonical folder alias and rejects unconfigured physical schema"() {
        def aliases = [vortex_dsa1_owner: 'dsa']
        def result = normalize('<lineage><procedure name="load"/></lineage>',
                'file:/sources/VORTEX_DSA1_OWNER/procedures/load.xir', 'dsa|buss', aliases)
        assertEquals('dsa', new XmlSlurper().parseText(result).procedure.@schema.text())
        def error = assertThrows(TransformerException) {
            normalize('<lineage><procedure name="other_owner.load"/></lineage>',
                    'file:/sources/dsa/procedures/load.xir', 'dsa|buss', aliases)
        }
        assertTrue(error.message.contains('unconfigured schema other_owner'))
    }

    @Test
    void "recognizes foreign aliases without an allowlist"() {
        def result = normalize('''
<lineage><procedure name="OWNER_A.load"><call schema="OWNER_B" procedure="other"/></procedure></lineage>
''', 'file:/sources/load.xir', '', [owner_a: 'alpha', owner_b: 'beta'])
        def doc = new XmlSlurper().parseText(result)
        assertEquals('alpha', doc.procedure.@schema.text())
        assertEquals(0, doc.procedure.call.size())
        assertEquals('cross-domain-call', doc.procedure.diagnostic.@kind.text())
    }

    @Test
    void "omits foreign references and qualifies SQL flows with their schema"() {
        def observed = '''
<lineage source="load.sql">
  <procedure name="alpha.load">
    <insert line="3"><to name="alpha.result"/><from name="alpha.input"/><from name="beta.secret"/></insert>
    <call schema="alpha" procedure="local"/><call schema="beta" procedure="foreign"/>
  </procedure>
  <view name="alpha.view1" line="8"><from name="alpha.input"/></view>
</lineage>
'''
        def normalized = normalize(observed, 'file:/sources/alpha/procedures/load.xir', 'alpha|beta')
        def doc = new XmlSlurper().parseText(normalized)
        assertEquals('alpha', doc.@schema.text())
        assertEquals('load', doc.procedure.@name.text())
        assertEquals(['input'], doc.procedure.insert.from.collect { it.@name.text() })
        assertEquals('local', doc.procedure.call.@procedure.text())
        assertEquals(['cross-domain-reference', 'cross-domain-call'],
                doc.'**'.findAll { it.name() == 'diagnostic' }.collect { it.@kind.text() })

        def flowsXml = transform('pipeline/3.direct-flow/src/main/xsl/direct-flow-sql.xsl', normalized)
        def flows = new XmlSlurper().parseText(flowsXml).'direct-flow'
        assertEquals(2, flows.size())
        assertTrue(flows.every { it.@source.text() == 'alpha.input' })
        assertEquals(['alpha.result', 'alpha.view1'], flows.collect { it.@target.text() })
        assertTrue(flows.every { it.@id.text().startsWith('sql|alpha|') })
        assertTrue(flows.every { it.evidence.@ref.text().startsWith('repo-a:load.sql#') })
    }

    @Test
    void "rejects ambiguous unqualified SQL without a schema folder"() {
        def error = assertThrows(TransformerException) {
            normalize('<lineage><procedure name="load"/></lineage>',
                    'file:/sources/procedures/load.xir', 'alpha|beta')
        }
        assertTrue(error.message.contains('Cannot determine one SQL schema'))
    }

    @Test
    void "uses single configured schema for unqualified SQL"() {
        def normalized = normalize('<lineage><procedure name="load"/></lineage>',
                'file:/sources/procedures/load.xir', 'alpha')
        assertEquals('alpha', new XmlSlurper().parseText(normalized).@schema.text())
    }

    @Test
    void "isolates mixed schemas and preserves package qualified procedures and calls"() {
        def normalized = normalize('''
<lineage source="mixed.sql">
  <package name="alpha.loader">
    <procedure name="first">
      <call schema="loader" procedure="second"/><call schema="" procedure="second"/>
      <call schema="alpha.other" procedure="run"/><call schema="other" procedure="run"/>
      <call schema="beta" procedure="foreign"/>
      <insert line="3"><to name="alpha.result"/><from name="alpha.input"/><from name="beta.secret"/></insert>
    </procedure>
    <procedure name="second"><insert><to name="alpha.second"/><from name="alpha.result"/></insert></procedure>
  </package>
  <package name="alpha.other"><procedure name="second"/></package>
  <procedure name="beta.load"><insert><to name="beta.dest"/><from name="beta.input"/></insert></procedure>
</lineage>
''', 'file:/sources/mixed.sql', 'alpha|beta')
        def doc = new XmlSlurper().parseText(normalized)
        assertEquals('', doc.@schema.text())
        def first = doc.package[0].procedure[0]
        assertEquals('loader.first', first.@name.text())
        assertEquals('alpha', first.@schema.text())
        assertEquals(['loader.second', 'loader.second', 'other.run', 'other.run'], first.call.collect { it.@procedure.text() })
        assertTrue(first.call.every { it.@schema.text() == 'alpha' })
        assertEquals('APPROXIMATE', first.call[3].@'resolution-status'.text())
        assertEquals(['ambiguous-package-or-schema', 'cross-domain-call', 'cross-domain-reference'], first.'**'.findAll {
            it.name() == 'diagnostic'
        }.collect { it.@kind.text() })
        assertEquals('loader.second', doc.package[0].procedure[1].@name.text())
        assertEquals('other.second', doc.package[1].procedure[0].@name.text())
        assertEquals('beta', doc.procedure.@schema.text())

        def flows = new XmlSlurper().parseText(transform('pipeline/3.direct-flow/src/main/xsl/direct-flow-sql.xsl', normalized)).'direct-flow'
        assertEquals(['alpha.input', 'alpha.result', 'beta.input'], flows.collect { it.@source.text() })
        assertEquals(['alpha.result', 'alpha.second', 'beta.dest'], flows.collect { it.@target.text() })
        assertEquals(['loader.first', 'loader.second', 'load'], flows.collect { it.@procedure.text() })
    }

    @Test
    void "extracts every package procedure and function body"() {
        def observed = transform('pipeline/2.observe/src/main/xsl/sql/extract.xsl', '''
<ast source="package.sql"><r name="create_package_body">
  <r name="package_name"><t type="REGULAR_ID">alpha</t><t type="PERIOD">.</t><t type="REGULAR_ID">loader</t></r>
  <r name="procedure_body"><r name="identifier"><t type="REGULAR_ID">first</t></r>
    <r name="statement"><r name="call_statement"><r name="routine_name">
      <t type="REGULAR_ID">loader</t><t type="PERIOD">.</t><t type="REGULAR_ID">second</t>
    </r></r></r>
  </r>
  <r name="procedure_body"><r name="identifier"><t type="REGULAR_ID">second</t></r></r>
  <r name="function_body"><r name="identifier"><t type="REGULAR_ID">third</t></r></r>
</r></ast>
''')
        def doc = new XmlSlurper().parseText(observed)
        assertEquals('alpha.loader', doc.package.@name.text())
        assertEquals(['first', 'second', 'third'], doc.package.procedure.collect { it.@name.text() })
        assertEquals('loader', doc.package.procedure[0].call.@schema.text())
        assertEquals('second', doc.package.procedure[0].call.@procedure.text())
    }

    @Test
    void "extracts overload signatures from package parameters"() {
        def observed = transform('pipeline/2.observe/src/main/xsl/sql/extract.xsl', '''
<ast source="package.sql"><r name="create_package_body">
  <r name="package_name"><t type="REGULAR_ID">loader</t></r>
  <r name="function_body"><r name="identifier"><t type="REGULAR_ID">convert</t></r>
    <r name="parameter"><r name="parameter_name"><t type="REGULAR_ID">p</t></r><t type="IN">IN</t>
      <r name="type_spec"><t type="NUMBER">NUMBER</t></r></r>
    <r name="type_spec"><t type="NUMBER">NUMBER</t></r>
  </r>
  <r name="function_body"><r name="identifier"><t type="REGULAR_ID">convert</t></r>
    <r name="parameter"><r name="parameter_name"><t type="REGULAR_ID">p</t></r>
      <r name="type_spec"><t type="VARCHAR2">VARCHAR2</t></r></r>
  </r>
</r></ast>''')
        def doc = new XmlSlurper().parseText(observed)
        assertEquals(['(number)', '(varchar2)'], doc.package.procedure.collect { it.@signature.text() })
    }

    @Test
    void "uses final create or replace view in a script"() {
        def observed = transform('pipeline/2.observe/src/main/xsl/sql/extract.xsl', '''
<ast><r name="unit_statement"><r name="create_view">
  <t type="REPLACE">REPLACE</t><r name="view_name"><t type="REGULAR_ID">v</t></r>
  <r name="tableview_name"><t type="REGULAR_ID">dual</t></r>
</r></r><r name="unit_statement"><r name="create_view">
  <t type="REPLACE">REPLACE</t><r name="view_name"><t type="REGULAR_ID">V</t></r>
  <r name="tableview_name"><t type="REGULAR_ID">input_table</t></r>
</r></r></ast>''')
        def doc = new XmlSlurper().parseText(observed)
        assertEquals(1, doc.view.size())
        assertEquals('input_table', doc.view.from.@name.text())
        assertEquals('', doc.view.@replace.text())
    }

    @Test
    void "does not stitch equal bare names across SQL domains"() {
        def merged = '''
<direct-flows-merged>
  <direct-flow id="alpha-1" source="alpha.input" target="alpha.shared" language="sql" schema="alpha"
      operation="insert" resolution-status="PROVEN"><evidence ref="a1"/></direct-flow>
  <direct-flow id="alpha-2" source="alpha.shared" target="alpha.output" language="sql" schema="alpha"
      operation="insert" resolution-status="PROVEN"><evidence ref="a2"/></direct-flow>
  <direct-flow id="beta-1" source="beta.shared" target="beta.output" language="sql" schema="beta"
      operation="insert" resolution-status="PROVEN"><evidence ref="b1"/></direct-flow>
</direct-flows-merged>
'''
        def stitched = new XmlSlurper().parseText(transform('pipeline/6.stitch/src/main/xsl/stitch-lineage.xsl', merged))
        def links = stitched.'stitch-links'.'stitch-link'
        assertEquals(1, links.size())
        assertEquals('alpha-1', links[0].@'from-direct-flow-id'.text())
        assertEquals('alpha-2', links[0].@'to-direct-flow-id'.text())
        assertFalse(links.any { it.@'to-direct-flow-id'.text() == 'beta-1' })
        assertEquals('alpha.input', stitched.'stitched-flows'.'stitched-flow'[0].@'source-fqn-candidates'.text())
    }

    private static String normalize(String xml, String systemId, String schemas, Map<String, String> aliases = [:]) {
        transform('pipeline/2.observe/src/main/xsl/sql/normalize-domain.xsl', xml,
                ['schema-names': schemas, 'schema-aliases': JsonOutput.toJson(aliases),
                 'source-root-uri': 'file:/sources/', 'source-key': 'repo-a'], systemId)
    }

    private static String transform(String stylesheet, String xml, Map<String, String> params = [:], String systemId = null) {
        def transformer = new TransformerFactoryImpl().newTransformer(new StreamSource(new File(stylesheet)))
        params.each { key, value -> transformer.setParameter(key, value) }
        def source = new StreamSource(new StringReader(xml))
        if (systemId != null) source.systemId = systemId
        def output = new StringWriter()
        transformer.transform(source, new StreamResult(output))
        output.toString()
    }
}
