package org.flowdigger.gradle.lineage

import groovy.xml.XmlSlurper
import groovy.xml.XmlUtil
import net.sf.saxon.TransformerFactoryImpl
import org.junit.jupiter.api.Test

import javax.xml.transform.stream.StreamResult
import javax.xml.transform.stream.StreamSource

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertTrue

class JavaValueLineageTest {
    private static final String OBSERVE = 'pipeline/2.observe/src/main/xsl/java/javaflow-extract.xsl'
    private static final String DIRECT = 'pipeline/3.direct-flow/src/main/xsl/direct-flow-java-merged.xsl'
    private static final String MERGE = 'pipeline/5.merge/src/main/xsl/merge-direct-flows.xsl'
    private static final String STITCH = 'pipeline/6.stitch/src/main/xsl/stitch-lineage.xsl'

    @Test
    void "uses Java fully qualified class identities across source sets and exports"() {
        def direct = [
                edge('alpha.one.Start', 'alpha.one.Shared', 'first'),
                edge('another.office.Shared', 'another.office.End', 'second'),
                edge('alpha.one.Shared', 'alpha.one.End', 'third')
        ].collect { transform(DIRECT, it) }
        def parsed = direct.collect { new XmlSlurper().parseText(it) }
        assertEquals('ao:Shared', parsed[0].'direct-flow'[0].@target.text())
        assertEquals('ao:Shared', parsed[1].'direct-flow'[0].@source.text())
        assertEquals('ao:End', parsed[1].'direct-flow'[0].@target.text())
        assertEquals('ao:End', parsed[2].'direct-flow'[0].@target.text())

        def entries = parsed.collectMany { it.'direct-flow'.collect { node ->
            XmlUtil.serialize(node).replaceFirst(/(?s)^<\?xml[^?]*\?>\s*/, '')
        } }.join()
        def mergedXml = transform(MERGE, "<direct-flows-catalog>${entries}</direct-flows-catalog>")
        def merged = new XmlSlurper().parseText(mergedXml).'direct-flow'
        assertEquals(3, merged.size())
        assertEquals(3, merged.collect { it.@id.text() }.unique().size())
        assertTrue(merged.any { it.@'source-fqn'.text() == 'another.office.Shared' })
        def start = merged.find { it.@'source-fqn'.text() == 'alpha.one.Start' }
        def sameDomain = merged.find { it.@'source-fqn'.text() == 'alpha.one.Shared' }
        def unrelated = merged.find { it.@'source-fqn'.text() == 'another.office.Shared' }

        def stitchedXml = transform(STITCH, mergedXml)
        def stitched = new XmlSlurper().parseText(stitchedXml)
        def links = stitched.'stitch-links'.'stitch-link'
        assertTrue(links.any { it.@'from-direct-flow-id'.text() == start.@id.text() &&
                it.@'to-direct-flow-id'.text() == sameDomain.@id.text() })
        assertFalse(links.any { it.@'from-direct-flow-id'.text() == start.@id.text() &&
                it.@'to-direct-flow-id'.text() == unrelated.@id.text() })
        def graph = new XmlSlurper().parseText(transform(
                'pipeline/8.export/src/main/xsl/stitched-to-graphml.xsl', stitchedXml))
        assertTrue(graph.graph.edge.any { it.@source.text() == 'alpha.one.Start' &&
                it.@target.text() == 'alpha.one.Shared' })
    }

    @Test
    void "resolves scoped parameters fields compound assignments and distinct receivers"() {
        def observed = new XmlSlurper().parseText(transform(OBSERVE, '''
<ast source="Worker.java"><r name="compilationunit">
  <r name="packageDeclaration"><r name="qualifiedName"><r name="identifier"><t type="IDENTIFIER">demo</t></r></r></r>
  <r name="classDeclaration"><r name="identifier"><t type="IDENTIFIER">Worker</t></r><r name="classBody">
    <r name="classBodyDeclaration"><r name="memberDeclaration"><r name="fieldDeclaration">
      <r name="typeType"><r name="classType"><r name="typeIdentifier"><t type="IDENTIFIER">String</t></r></r></r>
      <r name="variableDeclaratorId"><r name="identifier"><t type="IDENTIFIER" line="2" column="9">state</t></r></r>
    </r></r></r>
    <r name="classBodyDeclaration"><r name="memberDeclaration"><r name="methodDeclaration">
      <r name="identifier"><t type="IDENTIFIER" line="3" column="9">work</t></r>
      <r name="formalParameters">
        <r name="formalParameter"><r name="typeType"><r name="classType"><r name="typeIdentifier"><t type="IDENTIFIER">String</t></r></r></r>
          <r name="variableDeclaratorId"><r name="identifier"><t type="IDENTIFIER">state</t></r></r></r>
        <r name="formalParameter"><r name="typeType"><r name="classType"><r name="typeIdentifier"><t type="IDENTIFIER">Worker</t></r></r></r>
          <r name="variableDeclaratorId"><r name="identifier"><t type="IDENTIFIER">left</t></r></r></r>
        <r name="formalParameter"><r name="typeType"><r name="classType"><r name="typeIdentifier"><t type="IDENTIFIER">Worker</t></r></r></r>
          <r name="variableDeclaratorId"><r name="identifier"><t type="IDENTIFIER">right</t></r></r></r>
      </r>
      <r name="methodBody"><r name="block">
        <r name="localVariableDeclaration">
          <r name="typeType"><r name="classType"><r name="typeIdentifier"><t type="IDENTIFIER">String</t></r></r></r>
          <r name="variableDeclarator"><r name="variableDeclaratorId"><r name="identifier"><t type="IDENTIFIER" line="4" column="11">copy</t></r></r>
            <r name="variableInitializer"><r name="expression"><r name="primary"><r name="identifier"><t type="IDENTIFIER" line="4" column="18">state</t></r></r></r></r>
          </r>
        </r>
        <r name="expression">
          <r name="expression"><r name="expression"><r name="primary"><t type="THIS" line="5" column="4">this</t></r></r>
            <t type="DOT">.</t><r name="identifier"><t type="IDENTIFIER">state</t></r></r>
          <t type="ASSIGN">=</t>
          <r name="expression"><r name="primary"><r name="identifier"><t type="IDENTIFIER">copy</t></r></r></r>
        </r>
        <r name="expression">
          <r name="expression"><r name="primary"><r name="identifier"><t type="IDENTIFIER" line="6" column="4">copy</t></r></r></r>
          <t type="ADD_ASSIGN">+=</t>
          <r name="expression"><r name="primary"><r name="identifier"><t type="IDENTIFIER">state</t></r></r></r>
        </r>
        <r name="expression">
          <r name="expression"><r name="expression"><r name="primary"><r name="identifier"><t type="IDENTIFIER" line="7" column="4">left</t></r></r></r>
            <t type="DOT">.</t><r name="identifier"><t type="IDENTIFIER">item</t></r></r>
          <t type="ASSIGN">=</t>
          <r name="expression"><r name="primary"><r name="identifier"><t type="IDENTIFIER">state</t></r></r></r>
        </r>
        <r name="expression">
          <r name="expression"><r name="expression"><r name="primary"><r name="identifier"><t type="IDENTIFIER" line="8" column="4">right</t></r></r></r>
            <t type="DOT">.</t><r name="identifier"><t type="IDENTIFIER">item</t></r></r>
          <t type="ASSIGN">=</t>
          <r name="expression"><r name="primary"><r name="identifier"><t type="IDENTIFIER">state</t></r></r></r>
        </r>
        <r name="statement"><t type="RETURN" line="9" column="4">return</t><r name="expression"><r name="primary">
          <r name="expression"><r name="expression"><r name="primary"><t type="THIS">this</t></r></r>
            <t type="DOT">.</t><r name="identifier"><t type="IDENTIFIER">state</t></r></r>
        </r></r></r>
      </r></r>
    </r></r></r>
  </r></r>
</r></ast>
''', ['source-key': 'worker']))
        def method = observed.methods.method[0]
        assertEquals('demo.Worker#work(java.lang.String,demo.Worker,demo.Worker)', method.@id.text())
        def flows = method.'value-flows'.'value-flow'
        assertTrue(flows.any { it.@source.text().contains('|param|1|state') &&
                it.@target.text().contains('|local|copy@4:11') && it.@'resolution-status'.text() == 'PROVEN' })
        assertTrue(flows.any { it.@source.text().contains('|local|copy@4:11') &&
                it.@target.text() == 'java|demo.Worker|field|this|state' &&
                it.@'resolution-status'.text() == 'APPROXIMATE' })
        assertTrue(flows.any { it.@source.text().contains('|local|copy@4:11') &&
                it.@target.text().contains('|local|copy@4:11') &&
                it.@'resolution-status'.text() == 'APPROXIMATE' })
        assertTrue(flows.any { it.@source.text() == 'java|demo.Worker|field|this|state' &&
                it.@target.text().endsWith('|return') })
        def objectFields = flows.findAll { it.@target.text().contains('|field|receiver=') }
        assertEquals(2, objectFields.size())
        assertEquals(2, objectFields.collect { it.@target.text() }.unique().size())
        assertTrue(objectFields.every { it.@'resolution-status'.text() == 'APPROXIMATE' })
    }

    @Test
    void "selects exact overloads and reports ambiguous calls as unresolved"() {
        def xml = '''
<flow-graph-merged><edges/><methods>
  <method id="demo.App#run()" owner="demo.App" name="run" source="app:App.java" line="1:0" owned="true">
    <parameters/><value-flows/><calls>
      <call id="exact" result-id="exact|return" owner="demo.Worker" name="process" receiver="worker1" line="4:8">
        <arguments><argument position="1" type="java.lang.String"><read ref="request" resolution-status="PROVEN"/></argument></arguments>
      </call>
      <call id="ambiguous" result-id="ambiguous|return" owner="demo.Worker" name="process" receiver="worker2" line="5:8">
        <arguments><argument position="1" type=""><read ref="unknown" resolution-status="UNRESOLVED"/></argument></arguments>
      </call>
    </calls>
  </method>
  <method id="string" owner="demo.Worker" name="process" source="worker:Worker.java" line="10:4" return-id="string-return" owned="false">
    <parameters><parameter position="1" type="java.lang.String" id="string-param"/></parameters><value-flows/><calls/>
  </method>
  <method id="int" owner="demo.Worker" name="process" source="worker:Worker.java" line="20:4" return-id="int-return" owned="false">
    <parameters><parameter position="1" type="int" id="int-param"/></parameters><value-flows/><calls/>
  </method>
</methods></flow-graph-merged>
'''
        def flows = new XmlSlurper().parseText(transform(DIRECT, xml)).'direct-flow'
        def argument = flows.find { it.@source.text() == 'request' && it.@target.text() == 'string-param' }
        assertEquals('APPROXIMATE', argument.@'resolution-status'.text())
        assertEquals(['app:App.java#L4C8', 'worker:Worker.java#L10C4'], argument.evidence.collect { it.@ref.text() })
        assertFalse(flows.any { it.@source.text() == 'request' && it.@target.text() == 'int-param' })
        assertTrue(flows.any { it.@source.text() == 'worker2' && it.@operation.text() == 'call' &&
                it.@'resolution-status'.text() == 'UNRESOLVED' })
        assertTrue(flows.any { it.@source.text() == 'unknown' &&
                it.@target.text().startsWith('__unresolved__|') &&
                it.@'resolution-status'.text() == 'UNRESOLVED' })
    }

    private static String edge(String source, String target, String file) {
        """<flow-graph-merged><edges><edge kind="method-call" source="${source}" target="${target}"
          method="run" via="worker" resolution-status="APPROXIMATE">
          <sources><source file="${file}.java"><line n="1"/></source></sources>
        </edge></edges><methods/></flow-graph-merged>"""
    }

    private static String transform(String stylesheet, String input, Map<String, String> params = [:]) {
        def transformer = new TransformerFactoryImpl().newTransformer(new StreamSource(new File(stylesheet)))
        params.each { key, value -> transformer.setParameter(key, value) }
        def result = new StringWriter()
        transformer.transform(new StreamSource(new StringReader(input)), new StreamResult(result))
        result.toString()
    }
}
