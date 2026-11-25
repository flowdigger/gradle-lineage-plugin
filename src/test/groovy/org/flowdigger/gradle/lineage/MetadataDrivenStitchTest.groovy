package org.flowdigger.gradle.lineage

import groovy.json.JsonSlurper
import groovy.xml.XmlSlurper
import net.sf.saxon.TransformerFactoryImpl
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import javax.xml.transform.stream.StreamResult
import javax.xml.transform.stream.StreamSource

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertTrue

class MetadataDrivenStitchTest {
    @TempDir
    File tempDir

    @Test
    void "uses application calls and transformed distribution configuration"() {
        def work = new File(tempDir, 'work')
        def appDir = new File(work, 'lineage/app/xml')
        def configDir = new File(work, 'configuration')
        appDir.mkdirs()
        configDir.mkdirs()
        write(work, 'lineage/call-tree.alpha.xml', '''
<calls schema="alpha"><call name="root"><call name="leaf"/></call></calls>
''')
        write(work, 'lineage/procedure.alpha.xml', '''
<procedures xmlns:l="urn:xmlast:lineage" xmlns:r="urn:xmlast:graph">
  <l:procedure name="root"><l:referenced-tables><l:table name="output"/></l:referenced-tables>
    <r:graph><r:to name="output"><r:from name="input"/></r:to></r:graph></l:procedure>
  <l:procedure name="leaf"><l:referenced-tables><l:table name="output"/></l:referenced-tables></l:procedure>
</procedures>
''')
        write(work, 'lineage/table-index.alpha.xml', '''
<tables schema="alpha"><table name="output"><procedure name="root"/></table></tables>
''')
        write(configDir, 'distribution.xml', '''
<distribution-definition><class class-code="MOVE" source-schema="alpha" target-schema="beta">
  <transfer source-table="output" target-table="input"/>
</class></distribution-definition>
''')
        def flows = write(work, 'merged.xml', '''
<direct-flows-merged><direct-flow schema="alpha" procedure="root"><evidence ref="source.sql#L3"/></direct-flow></direct-flows-merged>
''')
        def model = write(work, 'model.xml', '''
<model><applicationcomponent name="Importer"><app>
  <database name="alpha"><calls><call name="root"/><call name="unknown"/></calls></database>
  <distributions><distribution class-code="MOVE"/><distribution class-code="MISSING"/></distributions>
</app></applicationcomponent></model>
''')
        run('pipeline/6.stitch/src/main/xsl/call-app.xsl', model,
                ['work-uri': work.toURI().toString(), 'configuration-uri': collection(configDir),
                 'direct-flows-uri': flows.toURI().toString()], new File(work, 'processed.xml'))

        def appFile = new File(appDir, 'importer.xml')
        assertTrue(appFile.isFile())
        def app = new XmlSlurper().parse(appFile)
        assertEquals(['root', 'unknown'], app.database.calls.call.collect { it.@name.text() })
        assertEquals('leaf', app.database.calls.call[0].call.@name.text())
        assertEquals('UNRESOLVED', app.database.calls.call[1].@'resolution-status'.text())
        def procedure = app.database.procedures.procedure.find { it.@name.text() == 'root' }
        assertEquals('source.sql#L3', procedure.evidence.@ref.text())
        assertEquals('alpha.output', procedure.'**'.find { it.name() == 'to' }.@name.text())
        assertEquals('alpha.input', procedure.'**'.find { it.name() == 'from' }.@name.text())
        def distribution = app.distributions.distribution.find { it.@'class-code'.text() == 'MOVE' }
        assertEquals('alpha', distribution.@'source-schema'.text())
        assertEquals('beta', distribution.@'target-schema'.text())
        assertEquals('beta.input', distribution.transfer.'**'.find { it.name() == 'to' }.@name.text())
        assertEquals('UNRESOLVED', app.distributions.distribution.find { it.@'class-code'.text() == 'MISSING' }.@'resolution-status'.text())

        def graphXml = output('pipeline/8.export/src/main/xsl/app-to-graphml.xsl', appFile)
        def graph = new XmlSlurper().parseText(graphXml)
        assertTrue(graph.graph.edge.any { it.@source.text() == 'alpha.output' && it.@target.text() == 'beta.input' }, graphXml)
    }

    @Test
    void "preserves explicit cross-domain declarations and unresolved endpoints in exports"() {
        def configDir = new File(tempDir, 'config')
        def appDir = new File(tempDir, 'apps')
        configDir.mkdirs()
        appDir.mkdirs()
        write(configDir, 'distribution.xml', '''
<distribution-definition><class class-code="MOVE" source-schema="alpha" target-schema="beta">
  <transfer source-table="shared" target-table="input"/>
  <transfer source-table="missing" target-table="lost"/>
  <transfer source-table="incomplete"/>
</class></distribution-definition>
''')
        write(appDir, 'app.xml', '''
<applicationcomponent name="Importer">
  <distribution class-code="MOVE" source-schema="alpha" target-schema="beta">
    <transfer source-table="shared" target-table="input"/>
  </distribution>
  <distribution class-code="UNKNOWN" resolution-status="UNRESOLVED"/>
</applicationcomponent>
''')
        def merged = write(tempDir, 'flows.xml', '''
<direct-flows-merged>
  <direct-flow id="alpha-1" source="input" target="shared" language="sql" schema="alpha"
      operation="insert" resolution-status="PROVEN"><evidence ref="alpha.sql#1"/></direct-flow>
  <direct-flow id="alpha-2" source="shared" target="output" language="sql" schema="alpha"
      operation="insert" resolution-status="PROVEN"><evidence ref="alpha.sql#2"/></direct-flow>
  <direct-flow id="beta-1" source="input" target="output" language="sql" schema="beta"
      operation="insert" resolution-status="PROVEN"><evidence ref="beta.sql#1"/></direct-flow>
  <direct-flow id="beta-2" source="shared" target="output" language="sql" schema="beta"
      operation="insert" resolution-status="PROVEN"><evidence ref="beta.sql#2"/></direct-flow>
</direct-flows-merged>
''')
        def stitchedFile = new File(tempDir, 'stitched.xml')
        run('pipeline/6.stitch/src/main/xsl/stitch-lineage.xsl', merged,
                ['configuration-uri': collection(configDir), 'application-uri': collection(appDir)], stitchedFile)
        def stitched = new XmlSlurper().parse(stitchedFile)
        def declarations = stitched.'declared-links'.'declared-link'
        assertEquals(2, declarations.size())
        def resolved = declarations.find { it.@source.text() == 'alpha.shared' }
        assertEquals('beta.input', resolved.@target.text())
        assertEquals('DECLARED', resolved.@'resolution-status'.text())
        assertEquals('Importer', resolved.@applications.text())
        assertEquals(2, resolved.evidence.size())
        def unresolved = declarations.find { it.@source.text() == 'alpha.missing' }
        assertEquals('UNRESOLVED', unresolved.@'source-resolution'.text())
        assertEquals('UNRESOLVED', unresolved.@'target-resolution'.text())
        assertEquals(2, stitched.'declaration-diagnostics'.'unresolved-declaration'.size())
        def links = stitched.'stitch-links'.'stitch-link'
        assertTrue(links.any { it.@'from-direct-flow-id'.text() == 'alpha-1' &&
                it.@'to-direct-flow-id'.text() == 'alpha-2' })
        assertTrue(links.any { it.@'from-direct-flow-id'.text() == 'alpha-1' &&
                it.@'to-direct-flow-id'.text() == 'beta-1' &&
                it.@'declaration-id'.text() == resolved.@id.text() })
        assertFalse(links.any { it.@'from-direct-flow-id'.text() == 'alpha-1' &&
                it.@'to-direct-flow-id'.text() == 'beta-2' })

        def graph = new XmlSlurper().parseText(output('pipeline/8.export/src/main/xsl/stitched-to-graphml.xsl', stitchedFile))
        def graphEdge = graph.graph.edge.find { it.@source.text() == 'alpha.missing' && it.@target.text() == 'beta.lost' }
        assertEquals('UNRESOLVED', graphEdge.data.find { it.@key.text() == 'sourceResolution' }.text())
        def rdf = new XmlSlurper().parseText(output('pipeline/8.export/src/main/xsl/stitched-to-rdf.xsl', stitchedFile))
        def rdfDeclaration = rdf.'**'.find { it.name() == 'Description' && it.'**'.any { child ->
            child.name() == 'source' && child.text() == 'alpha.missing'
        } }
        assertEquals('UNRESOLVED', rdfDeclaration.'**'.find { it.name() == 'sourceResolution' }.text())
        def json = new JsonSlurper().parseText(output('pipeline/8.export/src/main/xsl/stitched-to-json.xsl', stitchedFile))
        def missingEdge = json.edges.find { it.source == 'alpha.missing' }
        assertEquals('declared-link', missingEdge.kind)
        assertEquals('UNRESOLVED', missingEdge.sourceResolution)
        assertFalse(missingEdge.evidence.isEmpty())
    }

    private static File write(File root, String path, String content) {
        def file = new File(root, path)
        file.parentFile.mkdirs()
        file.text = content
        file
    }

    private static String collection(File dir) {
        "${dir.toURI()}?select=*.xml;recurse=yes;on-error=ignore"
    }

    private static void run(String stylesheet, File input, Map<String, String> params, File output) {
        def transformer = new TransformerFactoryImpl().newTransformer(new StreamSource(new File(stylesheet)))
        params.each { key, value -> transformer.setParameter(key, value) }
        transformer.transform(new StreamSource(input), new StreamResult(output))
    }

    private static String output(String stylesheet, File input) {
        def transformer = new TransformerFactoryImpl().newTransformer(new StreamSource(new File(stylesheet)))
        def result = new StringWriter()
        transformer.transform(new StreamSource(input), new StreamResult(result))
        result.toString()
    }
}
