package org.flowdigger.gradle.lineage

import groovy.xml.XmlSlurper
import net.sf.saxon.TransformerFactoryImpl
import org.junit.jupiter.api.Test

import javax.xml.transform.stream.StreamResult
import javax.xml.transform.stream.StreamSource

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertTrue

class TypedStitchingRefsTest {
    private static final String SQL = 'pipeline/3.direct-flow/src/main/xsl/direct-flow-sql.xsl'
    private static final String JAVA = 'pipeline/3.direct-flow/src/main/xsl/direct-flow-java-merged.xsl'
    private static final String MERGE = 'pipeline/5.merge/src/main/xsl/merge-direct-flows.xsl'
    private static final String STITCH = 'pipeline/6.stitch/src/main/xsl/stitch-lineage.xsl'
    private static final Map<String, String> SYSTEM = ['system-id': 'orders']

    private static final String SQL_OBSERVATION = '''
<lineage schema="dsa" source-set="sql" source="load.sql">
  <procedure name="pkg_cust.load" schema="dsa">
    <insert line="4"><to name="customer"/><from name="stg_customer"/><from name="&quot;MixedCase&quot;"/></insert>
  </procedure>
  <view name="v_customer" schema="dsa" line="9"><from name="customer"/></view>
</lineage>'''

    @Test
    void "emits typed SQL refs only when system id is configured"() {
        def legacy = parse(transform(SQL, SQL_OBSERVATION)).'direct-flow'
        assertTrue(legacy.every { it.@'source-ref'.text() == '' && it.@kind.text() == '' })

        def flows = parse(transform(SQL, SQL_OBSERVATION, SYSTEM)).'direct-flow'
        def insert = flows.find { it.@source.text() == 'dsa.stg_customer' }
        assertEquals('dataflow', insert.@kind.text())
        assertEquals('urn:fd:table:orders:dsa:stg_customer', insert.@'source-ref'.text())
        assertEquals('urn:fd:table:orders:dsa:customer', insert.@'target-ref'.text())
        assertTrue(flows.any { it.@'source-ref'.text() == 'urn:fd:table:orders:dsa:MixedCase' })
        def view = flows.find { it.@operation.text() == 'view' }
        assertEquals('urn:fd:table:orders:dsa:customer', view.@'source-ref'.text())
        assertEquals('urn:fd:view:orders:dsa:v_customer', view.@'target-ref'.text())
    }

    @Test
    void "maps Java value ids and class edges to typed refs"() {
        def xml = '''
<flow-graph-merged>
  <edges><edge kind="method-call" source="demo.Api" target="demo.Repo" method="save" via="repo">
    <sources><source file="Api.java"><line n="3"/></source></sources></edge></edges>
  <methods>
    <method id="demo.Api#save(java.lang.String)" owner="demo.Api" name="save" source="Api.java" line="2:4"
            return-id="java|demo.Api#save(java.lang.String)|return" owned="true">
      <parameters><parameter position="1" name="name" type="java.lang.String"
                             id="java|demo.Api#save(java.lang.String)|param|1|name"/></parameters>
      <value-flows>
        <value-flow source="java|demo.Api#save(java.lang.String)|param|1|name"
                    target="java|demo.Api#save(java.lang.String)|local|copy@3:8" kind="assign" line="3:8" resolution-status="PROVEN"/>
        <value-flow source="java|demo.Api#save(java.lang.String)|local|copy@3:8"
                    target="java|demo.Customer|field|receiver=x|name" kind="assign" line="4:8" resolution-status="APPROXIMATE"/>
        <value-flow source="java|demo.Api|field|static|PREFIX"
                    target="java|demo.Api#save(java.lang.String)|return" kind="return" line="5:8" resolution-status="PROVEN"/>
        <value-flow source="java|demo.Api#save(java.lang.String)|literal|6:4"
                    target="java|demo.Api|field|this|last" kind="assign" line="6:4" resolution-status="PROVEN"/>
      </value-flows>
      <calls/>
    </method>
  </methods>
</flow-graph-merged>'''
        def legacy = parse(transform(JAVA, xml)).'direct-flow'
        assertTrue(legacy.every { it.@kind.text() == '' && it.@'source-ref'.text() == '' })

        def flows = parse(transform(JAVA, xml, SYSTEM)).'direct-flow'
        def edge = flows.find { it.@operation.text() == 'invokes' }
        assertEquals('call', edge.@kind.text())
        assertEquals('urn:fd:class:orders:java:demo.Api', edge.@'source-ref'.text())
        assertEquals('urn:fd:class:orders:java:demo.Repo', edge.@'target-ref'.text())

        def param = flows.find { it.@source.text().endsWith('|param|1|name') }
        assertEquals('dataflow', param.@kind.text())
        assertEquals('urn:fd:param:orders:java:demo.Api.save(java.lang.String)#0', param.@'source-ref'.text())
        assertEquals('urn:fd:local:orders:java:demo.Api.save(java.lang.String)#copy@3%3A8', param.@'target-ref'.text())
        assertTrue(flows.any { it.@'target-ref'.text() == 'urn:fd:field:orders:java:demo.Customer.name' })
        assertTrue(flows.any { it.@'source-ref'.text() == 'urn:fd:field:orders:java:demo.Api.PREFIX' &&
                it.@'target-ref'.text() == 'urn:fd:return:orders:java:demo.Api.save(java.lang.String)' })
        def literal = flows.find { it.@source.text().contains('|literal|') }
        assertEquals('', literal.@'source-ref'.text())
        assertEquals('urn:fd:field:orders:java:demo.Api.last', literal.@'target-ref'.text())
    }

    @Test
    void "merge promotes table refs to view refs when a view definition is observed"() {
        def sqlFlows = parse(transform(SQL, SQL_OBSERVATION, SYSTEM))
        def reader = '''<direct-flow id="sql|dsa|report|insert|v_customer|report" source="dsa.v_customer" target="dsa.report"
            schema="dsa" language="sql" operation="insert" derivation-rule="sql.statement.read-write" resolution-status="PROVEN"
            kind="dataflow" source-ref="urn:fd:table:orders:dsa:v_customer" target-ref="urn:fd:table:orders:dsa:report">
            <evidence ref="report.sql#L1"/></direct-flow>'''
        def merged = parse(transform(MERGE, "<direct-flows-catalog>${children(sqlFlows)}${reader}</direct-flows-catalog>")).'direct-flow'
        def promoted = merged.find { it.@source.text() == 'dsa.v_customer' }
        assertEquals('urn:fd:view:orders:dsa:v_customer', promoted.@'source-ref'.text())
        assertEquals('urn:fd:table:orders:dsa:report', promoted.@'target-ref'.text())
        assertEquals('dataflow', promoted.@kind.text())
    }

    @Test
    void "stitches Java and SQL dataflows on equal refs but never mixes relation kinds"() {
        def merged = '''<direct-flows-merged>
  <direct-flow id="java|a" source="java|demo.Repo#save(demo.Customer)|param|1|c" target="dsa.customer" operation="sink"
      derivation-rule="java.catalog.sink" resolution-status="APPROXIMATE" language="java" kind="dataflow"
      source-ref="urn:fd:param:orders:java:demo.Repo.save(demo.Customer)#0" target-ref="urn:fd:table:orders:dsa:customer">
    <evidence ref="Repo.java#L9"/></direct-flow>
  <direct-flow id="java|b" source="demo.Repo" target="customer" operation="invokes"
      derivation-rule="java.expression.flow" resolution-status="APPROXIMATE" language="java" kind="call"
      source-ref="urn:fd:class:orders:java:demo.Repo" target-ref="urn:fd:table:orders:dsa:customer">
    <evidence ref="Repo.java#L10"/></direct-flow>
  <direct-flow id="sql|c" source="dsa.customer" target="dsa.customer_hist" operation="insert" schema="dsa"
      derivation-rule="sql.statement.read-write" resolution-status="PROVEN" language="sql" kind="dataflow"
      source-ref="urn:fd:table:orders:dsa:customer" target-ref="urn:fd:table:orders:dsa:customer_hist">
    <evidence ref="hist.sql#L2"/></direct-flow>
  <direct-flow id="sql|d" source="other.customer" target="other.x" operation="insert" schema="other"
      derivation-rule="sql.statement.read-write" resolution-status="PROVEN" language="sql" kind="dataflow"
      source-ref="urn:fd:table:other-sys:dsa:customer" target-ref="urn:fd:table:other-sys:dsa:x">
    <evidence ref="x.sql#L2"/></direct-flow>
</direct-flows-merged>'''
        def stitched = parse(transform(STITCH, merged))
        def links = stitched.'stitch-links'.'stitch-link'
        def javaToSql = links.find { it.@'from-direct-flow-id'.text() == 'java|a' && it.@'to-direct-flow-id'.text() == 'sql|c' }
        assertEquals('typed-ref-dataflow', javaToSql.@'evidence-kind'.text())
        assertEquals('urn:fd:table:orders:dsa:customer', javaToSql.@'evidence-value'.text())
        assertFalse(links.any { it.@'from-direct-flow-id'.text() == 'java|b' })
        assertFalse(links.any { it.@'to-direct-flow-id'.text() == 'sql|d' })
        def flow = stitched.'stitched-flows'.'stitched-flow'.find { it.@'direct-flow-id'.text() == 'java|a' }
        assertEquals('dataflow', flow.@kind.text())
        assertEquals('urn:fd:table:orders:dsa:customer', flow.@'target-ref'.text())
        assertEquals('dsa.customer', flow.@target.text())
    }

    @Test
    void "falls back to legacy endpoints for ref-less hops"() {
        def merged = '''<direct-flows-merged>
  <direct-flow id="j1" source="java|demo.A#f()|param|1|x" target="call-1|return" operation="return"
      derivation-rule="java.value.return" resolution-status="APPROXIMATE" language="java" kind="dataflow"
      source-ref="urn:fd:param:orders:java:demo.A.f()#0"><evidence ref="A.java#L1"/></direct-flow>
  <direct-flow id="j2" source="call-1|return" target="java|demo.A|field|this|y" operation="assign"
      derivation-rule="java.value.assign" resolution-status="APPROXIMATE" language="java" kind="dataflow"
      target-ref="urn:fd:field:orders:java:demo.A.y"><evidence ref="A.java#L2"/></direct-flow>
</direct-flows-merged>'''
        def link = parse(transform(STITCH, merged)).'stitch-links'.'stitch-link'
        assertEquals(1, link.size())
        assertEquals('fqn-or-schema-exact-match', link.@'evidence-kind'.text())
    }

    private static String children(def root) {
        root.'direct-flow'.collect { groovy.xml.XmlUtil.serialize(it).replaceFirst(/(?s)^<\?xml[^?]*\?>\s*/, '') }.join()
    }

    private static def parse(String xml) {
        new XmlSlurper().parseText(xml)
    }

    private static String transform(String stylesheet, String input, Map<String, String> params = [:]) {
        def transformer = new TransformerFactoryImpl().newTransformer(new StreamSource(new File(stylesheet)))
        params.each { key, value -> transformer.setParameter(key, value) }
        def result = new StringWriter()
        transformer.transform(new StreamSource(new StringReader(input), 'file:/tmp/typed-refs/input.xml'), new StreamResult(result))
        result.toString()
    }
}
