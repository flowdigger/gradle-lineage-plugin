package org.flowdigger.gradle.lineage

import org.flowdigger.gradle.lineage.pipeline.step6.Step6StitchTasksRegistrar
import org.flowdigger.gradle.lineage.pipeline.step7.Step7ValidateLineageTasksRegistrar
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import javax.xml.stream.XMLStreamException
import org.xml.sax.SAXException

import static org.junit.jupiter.api.Assertions.assertThrows

class XmlParserSecurityTest {
    @TempDir
    File tempDir

    @Test
    void "StAX validator rejects external entities"() {
        def secret = new File(tempDir, 'secret.xml')
        secret.text = '<stitched-flow direct-flow-id="external"/>'
        def input = new File(tempDir, 'stitched-lineage.xml')
        input.text = """<!DOCTYPE stitched-lineage [
<!ENTITY external SYSTEM "${secret.toURI()}">
]>
<stitched-lineage>&external;</stitched-lineage>
"""

        assertThrows(XMLStreamException) {
            def reader = Step7ValidateLineageTasksRegistrar.secureXmlInputFactory()
                    .createXMLStreamReader(input.newInputStream())
            try {
                while (reader.hasNext()) {
                    reader.next()
                }
            } finally {
                reader.close()
            }
        }
    }

    @Test
    void "DOM coverage parser rejects external entities"() {
        def secret = new File(tempDir, 'secret.xml')
        secret.text = '<applicationcomponent><database name="dsa"><java-lineage/></database></applicationcomponent>'
        def input = new File(tempDir, 'application.xml')
        input.text = """<!DOCTYPE applicationcomponent [
<!ENTITY external SYSTEM "${secret.toURI()}">
]>
&external;
"""

        assertThrows(SAXException) {
            Step6StitchTasksRegistrar.secureDocumentBuilderFactory()
                    .newDocumentBuilder()
                    .parse(input)
        }
    }
}
