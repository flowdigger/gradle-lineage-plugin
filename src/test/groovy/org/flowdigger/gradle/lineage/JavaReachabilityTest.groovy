package org.flowdigger.gradle.lineage

import groovy.xml.XmlSlurper
import net.sf.saxon.TransformerFactoryImpl
import org.junit.jupiter.api.Test

import javax.xml.transform.stream.StreamResult
import javax.xml.transform.stream.StreamSource

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertThrows
import static org.junit.jupiter.api.Assertions.assertTrue

class JavaReachabilityTest {
    private static final String DIRECT = 'pipeline/3.direct-flow/src/main/xsl/direct-flow-java-merged.xsl'
    private static final String REACH = 'pipeline/5.merge/src/main/xsl/lineage-reachability.xsl'

    private static String graph(String primary) {
        """
<flow-graph-merged>
  <types>
    <type name="demo.Repo" kind="interface" abstract="false"/>
    <type name="demo.JdbcRepo" kind="class" abstract="false"><implements type="demo.Repo"/>${primary == 'JdbcRepo' ? '<annotation name="org.springframework.context.annotation.Primary"/>' : ''}</type>
    <type name="demo.MemRepo" kind="class" abstract="false"><implements type="demo.Repo"/>${primary == 'MemRepo' ? '<annotation name="org.springframework.context.annotation.Primary"/>' : ''}</type>
    <type name="demo.BaseRepo" kind="class" abstract="true"><implements type="demo.Repo"/></type>
  </types>
  <edges/>
  <methods>
    <method id="demo.Svc#run(java.lang.String)" owner="demo.Svc" name="run" source="Svc.java" line="3" return-id="java|demo.Svc#run(java.lang.String)|return">
      <parameters><parameter position="1" name="v" id="java|demo.Svc#run(java.lang.String)|param|1|v" type="java.lang.String"/></parameters>
      <value-flows/>
      <calls><call id="java|demo.Svc#run(java.lang.String)|call|4:5" result-id="java|demo.Svc#run(java.lang.String)|call|4:5|return"
                   owner="demo.Repo" receiver="java|demo.Svc|field|this|repo" receiver-status="APPROXIMATE" name="save" line="4:5">
        <arguments><argument position="1" type="java.lang.String"><read ref="java|demo.Svc#run(java.lang.String)|param|1|v"/></argument></arguments>
      </call></calls>
    </method>
    <method id="demo.JdbcRepo#save(java.lang.String)" owner="demo.JdbcRepo" name="save" source="JdbcRepo.java" line="5" return-id="r1">
      <parameters><parameter position="1" name="v" id="java|demo.JdbcRepo#save(java.lang.String)|param|1|v" type="java.lang.String"/></parameters>
      <value-flows/><calls/>
    </method>
    <method id="demo.MemRepo#save(java.lang.String)" owner="demo.MemRepo" name="save" source="MemRepo.java" line="5" return-id="r2">
      <parameters><parameter position="1" name="v" id="java|demo.MemRepo#save(java.lang.String)|param|1|v" type="java.lang.String"/></parameters>
      <value-flows/><calls/>
    </method>
  </methods>
</flow-graph-merged>"""
    }

    @Test
    void "resolves interface calls to all implementors and narrows by primary"() {
        def all = argumentTargets(transform(DIRECT, graph('')))
        assertEquals(['java|demo.JdbcRepo#save(java.lang.String)|param|1|v', 'java|demo.MemRepo#save(java.lang.String)|param|1|v'], all)
        def primary = argumentTargets(transform(DIRECT, graph('MemRepo')))
        assertEquals(['java|demo.MemRepo#save(java.lang.String)|param|1|v'], primary)
    }

    private static final String FLOWS = '''
<direct-flows-merged>
  <direct-flow id="1" source="entry|http|POST /c" target="java|A#a()|param|1|x" operation="entry" language="java"
               source-ref="urn:fd:entry:ex:http:POST%20/c" target-ref="urn:fd:param:ex:java:A.a()#0"/>
  <direct-flow id="2" source="java|A#a()|param|1|x" target="dsa.raw.c" operation="sql-insert" language="java"
               source-ref="urn:fd:param:ex:java:A.a()#0" target-ref="urn:fd:column:ex:dsa:raw.c"/>
  <direct-flow id="3" source="dsa.raw.c" target="dsa.raw" operation="contained-in" language="java"
               source-ref="urn:fd:column:ex:dsa:raw.c" target-ref="urn:fd:table:ex:dsa:raw"/>
  <direct-flow id="4" source="java|A#a()" target="dsa.load" operation="proc-call" language="java"
               source-ref="urn:fd:method:ex:java:A.a()" target-ref="urn:fd:routine:ex:dsa:load"/>
  <direct-flow id="5" source="entry|http|POST /c" target="java|A#a()" operation="entry" language="java"
               source-ref="urn:fd:entry:ex:http:POST%20/c" target-ref="urn:fd:method:ex:java:A.a()"/>
  <direct-flow id="6" source="dsa.stage" target="dsa.final" operation="insert" language="sql" schema="dsa" procedure="load"
               source-ref="urn:fd:table:ex:dsa:stage" target-ref="urn:fd:table:ex:dsa:final" routine-ref="urn:fd:routine:ex:dsa:load"/>
  <direct-flow id="7" source="dsa.raw" target="dsa.valid" operation="insert" language="sql" schema="dsa" procedure="other"
               source-ref="urn:fd:table:ex:dsa:raw" target-ref="urn:fd:table:ex:dsa:valid"/>
  <direct-flow id="8" source="dsa.unrelated" target="dsa.other" operation="insert" language="sql" schema="dsa" procedure="x"
               source-ref="urn:fd:table:ex:dsa:unrelated" target-ref="urn:fd:table:ex:dsa:other"/>
</direct-flows-merged>'''

    @Test
    void "closes entry reachability across data flows and routine expansion"() {
        def entry = new XmlSlurper().parseText(transform(REACH, FLOWS)).entry
        assertEquals(1, entry.size())
        assertEquals('entry|http|POST /c', entry.@name.text())
        def reached = entry.reaches.collect { it.@name.text() }
        assertEquals(['dsa.raw.c', 'dsa.final', 'dsa.raw', 'dsa.valid', 'dsa.load'].sort(), reached.sort())
        assertTrue(entry.reaches.any { it.@kind.text() == 'routine' })
    }

    @Test
    void "fails when the closure budget is exhausted"() {
        def error = assertThrows(Exception) { transform(REACH, FLOWS, ['max-rounds-param': '1']) }
        assertTrue(String.valueOf(error.message).contains('did not converge within max-rounds=1'))
    }

    private static List<String> argumentTargets(String xml) {
        new XmlSlurper().parseText(xml).'direct-flow'.findAll { it.@operation.text() == 'argument' }
                .collect { it.@target.text() }.sort()
    }

    private static String transform(String stylesheet, String input, Map<String, String> params = [:]) {
        def transformer = new TransformerFactoryImpl().newTransformer(new StreamSource(new File(stylesheet)))
        params.each { k, v -> transformer.setParameter(k, v) }
        def writer = new StringWriter()
        transformer.transform(new StreamSource(new StringReader(input)), new StreamResult(writer))
        writer.toString()
    }
}
