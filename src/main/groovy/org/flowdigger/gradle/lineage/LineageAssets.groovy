package org.flowdigger.gradle.lineage

import org.gradle.api.GradleException
import org.gradle.api.Project

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Resolves default pipeline assets by logical path {@code <phase>/<kind>/<relative>},
 * e.g. {@code 6.stitch/xsl/call-app.xsl}. Kinds: xsl, schematron, xml, python.
 *
 * Root precedence:
 *   1. -PlineagePluginPipelineRoot / LINEAGE_PLUGIN_PIPELINE_ROOT (plugin source checkout)
 *   2. included build of this plugin (plugin source checkout)
 *   3. legacy <rootProject>/build-logic/pipeline when present
 *   4. packaged assets extracted to <rootProject>/.gradle/lineage-assets/<content-hash>/
 */
class LineageAssets {
    static final String RESOURCE_PREFIX = 'org/flowdigger/gradle/lineage/assets'
    static final List<String> PHASES = [
            '1.parse', '2.observe', '3.direct-flow', '4.validate-direct-flow', '5.merge',
            '6.stitch', '7.validate-lineage', '8.export', '9.publish'
    ]
    static final List<String> INCLUDED_BUILD_NAMES = ['gradle-lineage-plugin', 'lineage-build-logic']

    final String origin
    private final File root
    private final boolean sourceLayout

    private LineageAssets(String origin, File root, boolean sourceLayout) {
        this.origin = origin
        this.root = root
        this.sourceLayout = sourceLayout
    }

    static LineageAssets create(Project project) {
        def override = (project.findProperty('lineagePluginPipelineRoot')
                ?: project.providers.environmentVariable('LINEAGE_PLUGIN_PIPELINE_ROOT').orNull)?.toString()?.trim()
        if (override) {
            return new LineageAssets('lineagePluginPipelineRoot', project.file(override), true)
        }
        def includedBuild = project.gradle.includedBuilds.find { it.name in INCLUDED_BUILD_NAMES }
        if (includedBuild != null) {
            def pipelineDir = new File(includedBuild.projectDir, 'pipeline')
            if (pipelineDir.isDirectory()) {
                return new LineageAssets("included build '${includedBuild.name}'", pipelineDir, true)
            }
        }
        def legacy = new File(project.rootProject.projectDir, 'build-logic/pipeline')
        if (legacy.isDirectory()) {
            return new LineageAssets('build-logic/pipeline', legacy, true)
        }
        def cacheRoot = new File(project.rootProject.projectDir, '.gradle/lineage-assets')
        def extracted = project.providers.of(LineageAssetsValueSource) {
            parameters.cacheRoot.set(cacheRoot)
        }.get()
        return new LineageAssets('packaged', new File(extracted), false)
    }

    /** Absolute file for a logical asset path; fails listing available assets when unknown. */
    File file(String logicalPath) {
        def f = locate(logicalPath)
        if (!f.isFile()) {
            throw new GradleException("Unknown lineage default asset '${logicalPath}' (asset root: ${origin} -> ${root}). Available:\n  " + list().join('\n  '))
        }
        f
    }

    /** Absolute directory for a logical asset path prefix, e.g. {@code 6.stitch/xsl}. */
    File dir(String logicalPath) {
        def f = locate(logicalPath)
        if (!f.isDirectory()) {
            def dirs = list().collectMany { p ->
                def parts = p.tokenize('/')
                (1..<parts.size()).collect { parts[0..<it].join('/') }
            }.unique().sort()
            throw new GradleException("Unknown lineage default asset directory '${logicalPath}' (asset root: ${origin} -> ${root}). Available:\n  " + dirs.join('\n  '))
        }
        f
    }

    String path(String logicalPath) {
        file(logicalPath).absolutePath
    }

    List<String> list() {
        def out = []
        PHASES.each { phase ->
            ['xsl', 'schematron', 'xml', 'python'].each { kind ->
                def base = locate("${phase}/${kind}")
                if (base.isDirectory()) {
                    base.eachFileRecurse(groovy.io.FileType.FILES) { f ->
                        def rel = base.toPath().relativize(f.toPath()).toString().replace('\\', '/')
                        if (!rel.contains('__pycache__') && !rel.endsWith('.pyc') && !rel.startsWith('.venv/')) {
                            out << "${phase}/${kind}/${rel}".toString()
                        }
                    }
                }
            }
        }
        out.sort()
    }

    private File locate(String logicalPath) {
        def normalized = normalize(logicalPath)
        if (!sourceLayout) {
            return new File(root, normalized)
        }
        def parts = normalized.split('/', 3)
        if (parts.length < 2) {
            return new File(root, normalized)
        }
        def phase = parts[0]
        def kind = parts[1]
        def rest = parts.length > 2 ? parts[2] : ''
        def kindDir = kind == 'python' ? 'src/python' : "src/main/${kind}"
        rest ? new File(root, "${phase}/${kindDir}/${rest}") : new File(root, "${phase}/${kindDir}")
    }

    private static String normalize(String logicalPath) {
        def p = (logicalPath ?: '').toString().trim().replace('\\', '/').replaceAll('^/+', '').replaceAll('/+$', '')
        if (!p || p.split('/').any { it == '..' }) {
            throw new GradleException("Invalid lineage default asset path '${logicalPath}'. Expected <phase>/<kind>/<file>, e.g. 6.stitch/xsl/call-app.xsl")
        }
        p
    }

    static File extractPackaged(File cacheRoot, ClassLoader classLoader) {
        def entries = []
        PHASES.each { phase ->
            def index = classLoader.getResourceAsStream("${RESOURCE_PREFIX}/${phase}.index")
            if (index != null) {
                index.withCloseable { entries.addAll(it.getText('UTF-8').readLines()*.trim().findAll { it }) }
            }
        }
        if (entries.isEmpty()) {
            throw new GradleException("No packaged lineage assets found on plugin classpath (${RESOURCE_PREFIX}/*.index).")
        }
        def digest = MessageDigest.getInstance('SHA-256')
        def contents = [:]
        entries.sort().each { String entry ->
            def stream = classLoader.getResourceAsStream("${RESOURCE_PREFIX}/${entry}")
            if (stream == null) {
                throw new GradleException("Packaged lineage asset listed in index but missing: ${entry}")
            }
            byte[] bytes = stream.withCloseable { it.bytes }
            digest.update(entry.getBytes('UTF-8'))
            digest.update(bytes)
            contents[entry] = bytes
        }
        def hash = digest.digest().encodeHex().toString().take(16)
        def target = new File(cacheRoot, hash)
        def marker = new File(target, '.complete')
        if (marker.isFile()) {
            return target
        }
        cacheRoot.mkdirs()
        def staging = Files.createTempDirectory(cacheRoot.toPath(), "${hash}.tmp").toFile()
        try {
            contents.each { String entry, byte[] bytes ->
                def out = new File(staging, entry)
                out.parentFile.mkdirs()
                out.bytes = bytes
            }
            new File(staging, '.complete').text = entries.join('\n') + '\n'
            if (target.exists()) {
                // Concurrent extraction by another build already completed or left a partial dir.
                if (marker.isFile()) {
                    return target
                }
                target.deleteDir()
            }
            try {
                Files.move(staging.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(staging.toPath(), target.toPath())
            }
        } catch (Exception e) {
            if (marker.isFile()) {
                return target
            }
            throw new GradleException("Failed to extract packaged lineage assets to ${target}: ${e.message}", e)
        } finally {
            if (staging.exists()) {
                staging.deleteDir()
            }
        }
        target
    }
}
