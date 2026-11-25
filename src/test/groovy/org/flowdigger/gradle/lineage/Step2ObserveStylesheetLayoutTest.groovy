package org.flowdigger.gradle.lineage

import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertTrue

class Step2ObserveStylesheetLayoutTest {
    @Test
    void "stylesheets are organized by language and domain folders"() {
        def root = new File(System.getProperty('user.dir'), 'pipeline/2.observe/src/main/xsl')
        assertTrue(new File(root, 'sql/extract.xsl').isFile())
        assertTrue(new File(root, 'java/javaflow-extract.xsl').isFile())
        assertTrue(new File(root, 'config/configuration-prep.xsl').isFile())
        assertTrue(new File(root, 'docs/table2objects.xsl').isFile())
        assertTrue(new File(root, 'common/identity.xsl').isFile())
    }

    @Test
    void "legacy flat stylesheet locations are removed"() {
        def root = new File(System.getProperty('user.dir'), 'pipeline/2.observe/src/main/xsl')
        assertFalse(new File(root, 'extract.xsl').exists())
        assertFalse(new File(root, 'javaflow-extract.xsl').exists())
        assertFalse(new File(root, 'configuration-prep.xsl').exists())
        assertFalse(new File(root, 'table2objects.xsl').exists())
    }
}
