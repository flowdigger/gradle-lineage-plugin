package org.flowdigger.gradle.lineage

import groovy.xml.XmlSlurper
import net.sf.saxon.TransformerFactoryImpl
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import javax.xml.transform.stream.StreamResult
import javax.xml.transform.stream.StreamSource
import java.nio.file.Files
import java.nio.file.Path

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertTrue

class JavaSemanticObserveTest {
    private static final String OBSERVE = 'pipeline/2.observe/src/main/xsl/java/javaflow-extract.xsl'
    private static final String MERGE = 'pipeline/3.direct-flow/src/main/xsl/javaflow-merge.xsl'
    private static final String FIXTURES = 'src/test/resources/java-ast/intake'
    private static final String PKG = 'name.jurgenei.example.lineage.intake'

    @TempDir
    Path tempDir

    @Test
    void "emits record components as synthetic accessors and type facts"() {
        def graph = observe('CustomerIntake')
        def type = graph.types.type.find { it.@name.text() == "${PKG}.CustomerIntake" }
        assertEquals('record', type.@kind.text())
        assertEquals(['customerId', 'customerName', 'city', 'annualRevenue'], type.component.collect { it.@name.text() })
        def accessor = graph.methods.method.find { it.@id.text() == "${PKG}.CustomerIntake#customerName()" }
        assertEquals('record', accessor.@synthetic.text())
        assertEquals('java.lang.String', accessor.@'return-type'.text())
        assertEquals("java|${PKG}.CustomerIntake|field|this|customerName".toString(),
                accessor.'value-flows'.'value-flow'[0].@source.text())
    }

    @Test
    void "captures annotations implements and constant sql arguments"() {
        def controller = observe('CustomerIntakeController')
        def controllerType = controller.types.type[0]
        def mapping = controllerType.annotation.find { it.@name.text() == 'org.springframework.web.bind.annotation.RequestMapping' }
        assertEquals('/customers', mapping.value[0].@text.text())
        def submit = controller.methods.method.find { it.@name.text() == 'submit' }
        assertEquals('void', submit.@'return-type'.text())
        assertTrue(submit.annotation.any { it.@name.text() == 'org.springframework.web.bind.annotation.PostMapping' })
        assertTrue(submit.parameters.parameter[0].annotation.any {
            it.@name.text() == 'org.springframework.web.bind.annotation.RequestBody' })

        def repository = observe('JdbcRawCustomerRepository')
        def repoType = repository.types.type[0]
        assertEquals("${PKG}.RawCustomerRepository".toString(), repoType.implements[0].@type.text())
        def sqlField = repoType.field.find { it.@name.text() == 'INSERT_SQL' }
        assertEquals('true', sqlField.@static.text())
        assertTrue(sqlField.@value.text().startsWith('insert into raw_customer (customer_id'))
        def update = repository.methods.method.calls.call.find { it.@name.text() == 'update' }
        assertEquals('org.springframework.jdbc.core.JdbcTemplate', update.@owner.text())
        assertEquals(sqlField.@value.text(), update.arguments.argument[0].@value.text())
        assertEquals(5, update.arguments.argument.size())
    }

    @Test
    void "links chained receivers to the inner call"() {
        def service = observe('CustomerIntakeService')
        def trim = service.methods.method.calls.call.find { it.@name.text() == 'trim' }
        def inner = service.methods.method.calls.call.find { it.@name.text() == 'customerName' }
        assertEquals(inner.@id.text(), trim.@'receiver-call'.text())
        assertEquals("${inner.@id.text()}|return".toString(), trim.@receiver.text())
    }

    @Test
    void "generates lombok accessors and folds constant concatenation"() {
        def graph = observe('LombokProbe')
        def ids = graph.methods.method.collect { it.@id.text() }
        assertTrue(ids.contains("${PKG}.LombokProbe#getLabel()".toString()))
        assertTrue(ids.contains("${PKG}.LombokProbe#setLabel(java.lang.String)".toString()))
        assertTrue(ids.contains("${PKG}.LombokProbe#isActive()".toString()))
        assertTrue(ids.contains("${PKG}.LombokFieldProbe#getCode()".toString()))
        assertFalse(ids.contains("${PKG}.LombokFieldProbe#setCode(java.lang.String)".toString()))
        def setter = graph.methods.method.find { it.@id.text() == "${PKG}.LombokProbe#setLabel(java.lang.String)" }
        assertEquals("java|${PKG}.LombokProbe|field|this|label".toString(),
                setter.'value-flows'.'value-flow'[0].@target.text())
        def sql = graph.types.type.field.find { it.@name.text() == 'SQL' }
        assertEquals('insert into raw_customer (customer_id) values (?)', sql.@value.text())
    }

    @Test
    void "merges type facts across observations without duplicates"() {
        def dir = Files.createDirectories(tempDir.resolve('observe'))
        ['CustomerIntake', 'JdbcRawCustomerRepository', 'CustomerIntakeService', 'RawCustomerRepository'].each {
            Files.writeString(dir.resolve("${it}.xir"), observeText(it))
        }
        Files.writeString(dir.resolve('Copy.xir'), observeText('CustomerIntake'))
        def merged = new XmlSlurper().parseText(transform(MERGE, '<root/>', ['input-uri': dir.toUri().toString()]))
        def names = merged.types.type.collect { it.@name.text() }
        assertEquals(names.unique(false), names)
        assertTrue(names.contains("${PKG}.RawCustomerRepository".toString()))
        assertEquals('interface', merged.types.type.find { it.@name.text() == "${PKG}.RawCustomerRepository" }.@kind.text())
    }

    private def observe(String name) {
        new XmlSlurper().parseText(observeText(name))
    }

    private static String observeText(String name) {
        transform(OBSERVE, new File(FIXTURES, "${name}.xml").text, ['source-key': 'app'])
    }

    private static String transform(String stylesheet, String input, Map<String, String> params = [:]) {
        def factory = new TransformerFactoryImpl()
        def transformer = factory.newTransformer(new StreamSource(new File(stylesheet)))
        params.each { k, v -> transformer.setParameter(k, v) }
        def writer = new StringWriter()
        transformer.transform(new StreamSource(new StringReader(input), new File(FIXTURES).toURI().toString() + '/x.xml'),
                new StreamResult(writer))
        writer.toString()
    }
}
