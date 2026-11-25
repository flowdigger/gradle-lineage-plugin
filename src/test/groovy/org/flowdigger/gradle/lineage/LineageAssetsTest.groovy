package org.flowdigger.gradle.lineage

import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertThrows
import static org.junit.jupiter.api.Assertions.assertTrue

class LineageAssetsTest {
    @TempDir
    File tempDir

    @Test
    void "extracts every indexed packaged asset into content-hash directory"() {
        def cacheRoot = new File(tempDir, 'cache')
        def first = LineageAssets.extractPackaged(cacheRoot, LineageAssets.classLoader)
        def second = LineageAssets.extractPackaged(cacheRoot, LineageAssets.classLoader)

        assertEquals(first, second)
        assertTrue(new File(first, '.complete').isFile())
        def sourcePipeline = new File(System.getProperty('user.dir'), 'pipeline')
        def expected = []
        sourcePipeline.eachDir { phaseDir ->
            [xsl: 'src/main/xsl', schematron: 'src/main/schematron', xml: 'src/main/xml', python: 'src/python'].each { kind, rel ->
                def base = new File(phaseDir, rel)
                if (base.isDirectory()) {
                    base.eachFileRecurse(groovy.io.FileType.FILES) { f ->
                        def r = base.toPath().relativize(f.toPath()).toString().replace('\\', '/')
                        if (!r.contains('__pycache__') && !r.endsWith('.pyc')) {
                            expected << "${phaseDir.name}/${kind}/${r}".toString()
                        }
                    }
                }
            }
        }
        assertTrue(expected.size() > 0)
        expected.each { assertTrue(new File(first, it).isFile(), "Missing extracted asset ${it}") }
    }

    @Test
    void "source layout override maps logical paths onto pipeline sources"() {
        def project = ProjectBuilder.builder().withProjectDir(new File(tempDir, 'p')).build()
        project.ext.lineagePluginPipelineRoot = new File(System.getProperty('user.dir'), 'pipeline').absolutePath
        def assets = LineageAssets.create(project)

        assertEquals('lineagePluginPipelineRoot', assets.origin)
        assertTrue(assets.file('6.stitch/xsl/call-app.xsl').path.replace('\\', '/').endsWith('pipeline/6.stitch/src/main/xsl/call-app.xsl'))
        assertTrue(assets.file('8.export/python/main.py').path.replace('\\', '/').endsWith('pipeline/8.export/src/python/main.py'))
        assertTrue(assets.dir('2.observe/xsl/sql').isDirectory())
        assertTrue(assets.list().contains('4.validate-direct-flow/schematron/direct-flow-validation.sch'))
    }

    @Test
    void "rejects traversal and unknown paths"() {
        def project = ProjectBuilder.builder().withProjectDir(new File(tempDir, 'p')).build()
        project.ext.lineagePluginPipelineRoot = new File(System.getProperty('user.dir'), 'pipeline').absolutePath
        def assets = LineageAssets.create(project)

        assertThrows(GradleException) { assets.file('../build.gradle') }
        assertThrows(GradleException) { assets.file('') }
        def ex = assertThrows(GradleException) { assets.file('6.stitch/xsl/nope.xsl') }
        assertTrue(ex.message.contains('6.stitch/xsl/call-app.xsl'))
    }
}
