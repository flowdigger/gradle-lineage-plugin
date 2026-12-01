package org.flowdigger.gradle.lineage

import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertThrows
import static org.junit.jupiter.api.Assertions.assertTrue

class LineageConfigResolverTest {
    @TempDir
    File tempDir

    @Test
    void "normalizes aliases and schema allowlists case insensitively"() {
        def project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        def ext = baseExtension(tempDir)
        ext.schemaNames = ['VORTEX_DSA1_OWNER', 'buss']
        ext.schemaAliases = ['VORTEX_DSA1_OWNER': 'DSA', 'vortex_dsa2_owner': 'dsa']
        ext.repos.repo {
            uri.set('https://github.com/example/demo-lineage.git')
            sourceSet('sql') {
                parserPlugin.set('plsql')
                sourceDirectory.set('sql')
                includes.set(['**/*.sql'])
            }
        }
        def cfg = LineageConfigResolver.resolve(project, ext)
        assertEquals(['dsa', 'buss'], cfg.schemaNames)
        assertEquals(['dsa', 'buss'], cfg.sqlSourceSets[0].configuredSqlSchemas)
        assertEquals([vortex_dsa1_owner: 'dsa', vortex_dsa2_owner: 'dsa'], cfg.sqlSourceSets[0].schemaAliases)

        ext.schemaAliases = [:]
        assertEquals(['vortex_dsa1_owner', 'buss'], LineageConfigResolver.resolve(project, ext).schemaNames)
    }

    @Test
    void "validates optional systemId slug"() {
        def project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        def ext = baseExtension(tempDir)
        ext.repos.repo {
            uri.set('https://github.com/example/demo-lineage.git')
            sourceSet('sql') {
                parserPlugin.set('plsql')
                sourceDirectory.set('sql')
                includes.set(['**/*.sql'])
            }
        }
        assertEquals('', LineageConfigResolver.resolve(project, ext).systemId)
        ext.systemId = ' orders-db '
        assertEquals('orders-db', LineageConfigResolver.resolve(project, ext).systemId)
        ['Orders', 'orders_db', '-orders', 'orders-', 'a:b'].each { invalid ->
            ext.systemId = invalid
            assertTrue(assertThrows(GradleException) { LineageConfigResolver.resolve(project, ext) }
                    .message.contains('lineagePipeline.systemId'))
        }
    }

    @Test
    void "resolves java profile catalogs and source set components"() {
        def project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        def catalog = new File(tempDir, 'flow-catalog.xml')
        catalog.text = '<flow-catalog/>'
        def ext = baseExtension(tempDir)
        ext.profiles.profile('java') {
            catalogs.from(catalog)
        }
        ext.repos.repo {
            uri.set('https://github.com/example/demo-lineage.git')
            sourceSet('app') {
                parserPlugin.set('org.flowdigger.antlr.java')
                profile.set('java')
                sourceDirectory.set('src')
                includes.set(['**/*.java'])
                component.set('app-api')
                packageComponents.set(['demo.batch': 'app-batch'])
            }
        }
        def sourceSet = LineageConfigResolver.resolve(project, ext).javaSourceSets[0]
        assertEquals([catalog.absolutePath], sourceSet.catalogFiles)
        assertEquals('app-api', sourceSet.component)
        assertEquals(['demo.batch': 'app-batch'], sourceSet.packageComponents)

        ext.profiles.items.java.catalogs.set([new File(tempDir, 'missing.xml')])
        assertTrue(assertThrows(GradleException) { LineageConfigResolver.resolve(project, ext) }
                .message.contains('flow catalog does not exist'))
        ext.profiles.items.java.catalogs.set([])
        ext.repos.items[0].sourceSets[0].packageComponents.set(['demo..x': 'c'])
        assertTrue(assertThrows(GradleException) { LineageConfigResolver.resolve(project, ext) }
                .message.contains('packageComponents'))
    }

    @Test
    void "rejects conflicting and chained schema aliases"() {
        def project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        def ext = baseExtension(tempDir)
        ext.schemaAliases = ['OWNER': 'alpha', 'owner': 'beta']
        assertTrue(assertThrows(GradleException) { LineageConfigResolver.resolve(project, ext) }
                .message.contains('Conflicting schemaAliases'))
        ext.schemaAliases = [owner: 'middle', middle: 'domain']
        assertTrue(assertThrows(GradleException) { LineageConfigResolver.resolve(project, ext) }
                .message.contains('must be a canonical domain'))
        ext.schemaAliases = [owner: '']
        assertTrue(assertThrows(GradleException) { LineageConfigResolver.resolve(project, ext) }
                .message.contains('non-empty schema identifiers'))
    }

    @Test
    void "uses sourceSet schemas over derived and fallback values"() {
        def project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        def repoDir = new File(tempDir, 'demo-lineage')
        new File(repoDir, 'sql/buss').mkdirs()
        new File(repoDir, 'sql/cons').mkdirs()

        def ext = baseExtension(tempDir)
        ext.schemaNames = ['legacy_a', 'legacy_b']
        ext.repos.repo {
            uri.set('https://github.com/example/demo-lineage.git')
            sourceSet('sql') {
                parserPlugin.set('org.flowdigger.antlr.plsql')
                sourceDirectory.set('sql')
                schemas.set('SDP', 'DSA')
                includes.set(['**/*.sql'])
            }
        }

        def cfg = LineageConfigResolver.resolve(project, ext)
        assertEquals(['sdp', 'dsa'], cfg.schemaNames)
        assertEquals(['sdp', 'dsa'], cfg.sqlSourceSets[0].sqlSchemaNames)
    }

    @Test
    void "accepts parser strategy shorthand and normalizes it to plugin id"() {
        def project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        def ext = baseExtension(tempDir)
        ext.repos.repo {
            uri.set('https://github.com/example/demo-lineage.git')
            sourceSet('sql') {
                parserPlugin.set('plsql')
                sourceDirectory.set('sql')
                includes.set(['**/*.sql'])
            }
        }

        def cfg = LineageConfigResolver.resolve(project, ext)
        assertEquals('org.flowdigger.antlr.plsql', cfg.sqlSourceSets[0].parserPlugin)
        assertEquals('plsql', cfg.sqlSourceSets[0].profile)
    }

    @Test
    void "derives schemas from source directory folders when sourceSet schemas not configured"() {
        def project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        def repoDir = new File(tempDir, 'demo-lineage')
        new File(repoDir, 'sql/buss').mkdirs()
        new File(repoDir, 'sql/cons').mkdirs()
        new File(repoDir, 'sql/root-level.sql').text = 'select 1 from dual;'

        def ext = baseExtension(tempDir)
        ext.schemaNames = ['legacy_a']
        ext.repos.repo {
            uri.set('https://github.com/example/demo-lineage.git')
            sourceSet('sql') {
                parserPlugin.set('org.flowdigger.antlr.plsql')
                sourceDirectory.set('sql')
                includes.set(['**/*.sql'])
            }
        }

        def cfg = LineageConfigResolver.resolve(project, ext)
        assertEquals(['buss', 'cons'], cfg.schemaNames)
        assertEquals(['buss', 'cons'], cfg.sqlSourceSets[0].sqlSchemaNames)
    }

    @Test
    void "falls back to lineagePipeline schemaNames when source directory not available yet"() {
        def project = ProjectBuilder.builder().withProjectDir(tempDir).build()

        def ext = baseExtension(tempDir)
        ext.schemaNames = ['buss', 'cons']
        ext.repos.repo {
            uri.set('https://github.com/example/demo-lineage.git')
            sourceSet('sql') {
                parserPlugin.set('org.flowdigger.antlr.plsql')
                sourceDirectory.set('sql')
                includes.set(['**/*.sql'])
            }
        }

        def cfg = LineageConfigResolver.resolve(project, ext)
        assertEquals(['buss', 'cons'], cfg.schemaNames)
        assertEquals(['buss', 'cons'], cfg.sqlSourceSets[0].sqlSchemaNames)
    }

    @Test
    void "drops empty schema names from schema fan-out list"() {
        def project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        def repoDir = new File(tempDir, 'demo-lineage')
        new File(repoDir, 'sql/buss').mkdirs()
        new File(repoDir, 'sql/root-level.sql').text = 'select 1 from dual;'

        def ext = baseExtension(tempDir)
        ext.repos.repo {
            uri.set('https://github.com/example/demo-lineage.git')
            sourceSet('sql') {
                parserPlugin.set('org.flowdigger.antlr.plsql')
                sourceDirectory.set('sql')
                schemas.set('', 'buss')
                includes.set(['**/*.sql'])
            }
        }

        def cfg = LineageConfigResolver.resolve(project, ext)
        assertEquals(['buss'], cfg.schemaNames)
        assertEquals(['buss'], cfg.sqlSourceSets[0].sqlSchemaNames)
    }

    @Test
    void "uses fallback repo ref when ref is not set"() {
        def project = ProjectBuilder.builder().withProjectDir(tempDir).build()

        def ext = baseExtension(tempDir)
        ext.repos.repo {
            uri.set('https://github.com/example/demo-lineage.git')
            sourceSet('java') {
                parserPlugin.set('org.flowdigger.antlr.java')
                sourceDirectory.set('src/main/java')
                includes.set(['**/*.java'])
            }
        }

        def cfg = LineageConfigResolver.resolve(project, ext)
        assertEquals('main', cfg.repos[0].ref)
        assertEquals('fallback', cfg.repos[0].refSource)
    }

    @Test
    void "uses lineageRepoRef override when ref is not set"() {
        def project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        project.extensions.extraProperties.set('lineageRepoRef', 'release-branch')

        def ext = baseExtension(tempDir)
        ext.repos.repo {
            uri.set('https://github.com/example/demo-lineage.git')
            sourceSet('java') {
                parserPlugin.set('org.flowdigger.antlr.java')
                sourceDirectory.set('src/main/java')
                includes.set(['**/*.java'])
            }
        }

        def cfg = LineageConfigResolver.resolve(project, ext)
        assertEquals('release-branch', cfg.repos[0].ref)
        assertEquals('lineageRepoRef/LINEAGE_REPO_REF override', cfg.repos[0].refSource)
    }

    @Test
    void "uses buildRoot and ignores removed lineageBuildRoot project property"() {
        def project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        def ext = baseExtension(tempDir)
        project.extensions.extraProperties.set('lineageBuildRoot', new File(tempDir, 'old-root').absolutePath)

        assertEquals(ext.buildRoot, LineageConfigResolver.resolveBuildRoot(project, ext))
        project.extensions.extraProperties.set('buildRoot', new File(tempDir, 'override-root').absolutePath)
        assertEquals(new File(tempDir, 'override-root').absolutePath, LineageConfigResolver.resolveBuildRoot(project, ext))
    }

    @Test
    void "resolves profiles declared after repos and applies source-set overrides"() {
        def project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        def ext = baseExtension(tempDir)
        ext.repos {
            repo {
                uri.set('https://github.com/example/demo-lineage.git')
                sourceSet('java') {
                    parserPlugin.set('org.flowdigger.antlr.java')
                    sourceDirectory.set('src/main/java')
                    includes.set(['**/*.java'])
                    stages {
                        stage('deriveDirectFlows') {
                            stylesheet('directFlow', 'source.xsl')
                            dependsOn('sourcePreparation')
                        }
                    }
                }
                sourceSet('config') {
                    profile.set('config')
                    sourceDirectory.set('configuration')
                    includes.set(['**/*.xml'])
                }
            }
        }
        ext.profiles {
            profile('java') {
                stages {
                    stage('deriveDirectFlows') {
                        stylesheet('directFlow', 'profile.xsl')
                        stylesheet('mergeJava', 'merge.xsl')
                        dependsOn('profilePreparation')
                    }
                }
            }
        }

        def cfg = LineageConfigResolver.resolve(project, ext)
        def java = cfg.javaSourceSets[0]
        assertEquals('java', java.profile)
        assertEquals('source.xsl', java.stages.deriveDirectFlows.assets.directFlow)
        assertEquals('merge.xsl', java.stages.deriveDirectFlows.assets.mergeJava)
        assertEquals(['profilePreparation', 'sourcePreparation'], java.stages.deriveDirectFlows.dependencies)
        assertEquals('config', cfg.configSourceSets[0].profile)
        assertEquals(null, cfg.configSourceSets[0].parserPlugin)
    }

    @Test
    void "resolves named T-SQL profiles and rejects unknown profiles"() {
        def project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        def ext = baseExtension(tempDir)
        ext.profiles {
            profile('warehouse') {
                strategy.set('tsql')
            }
        }
        ext.repos {
            repo {
                uri.set('https://github.com/example/demo-lineage.git')
                sourceSet('warehouse') {
                    profile.set('warehouse')
                    parserPlugin.set('org.flowdigger.antlr.tsql')
                    sourceDirectory.set('sql')
                    includes.set(['**/*.sql'])
                }
            }
        }

        def cfg = LineageConfigResolver.resolve(project, ext)
        assertEquals('warehouse', cfg.sqlSourceSets[0].profile)
        assertEquals('tsql', cfg.sqlSourceSets[0].strategy)
        assertTrue(cfg.tsqlEnabled)
        ext.repos.items[0].sourceSets[0].profile.set('missing')
        def error = assertThrows(GradleException) { LineageConfigResolver.resolve(project, ext) }
        assertTrue(error.message.contains("Unknown lineage profile 'missing'"))
    }

    @Test
    void "rejects ignored assets and unknown parameter targets"() {
        def project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        def ext = baseExtension(tempDir)
        ext.repos {
            repo {
                uri.set('https://github.com/example/demo-lineage.git')
                sourceSet('java') {
                    parserPlugin.set('org.flowdigger.antlr.java')
                    sourceDirectory.set('src')
                    includes.set(['**/*.java'])
                    stages { stage('deriveDirectFlows') { stylesheet('directflow', 'typo.xsl') } }
                }
            }
        }
        def error = assertThrows(GradleException) { LineageConfigResolver.resolve(project, ext) }
        assertTrue(error.message.contains("Unknown asset(s) directflow"))
        def configuredStage = ext.repos.items[0].sourceSets[0].stages.items.deriveDirectFlows
        configuredStage.assets.clear()
        configuredStage.parameter('missing::option', 'value')
        error = assertThrows(GradleException) { LineageConfigResolver.resolve(project, ext) }
        assertTrue(error.message.contains("Unknown parameter target 'missing::option'"))
        configuredStage.parameters.clear()
        ext.stages { stage('validateLineage') { schema('wrong', 'rules.sch') } }
        error = assertThrows(GradleException) { LineageConfigResolver.resolve(project, ext) }
        assertTrue(error.message.contains("Unknown asset(s) wrong"))
    }

    @Test
    void "rejects assets that replacement tasks would ignore"() {
        def stage = new LineageStage('deriveDirectFlows')
        stage.stylesheet('directFlow', 'ignored.xsl')
        stage.replaceWith('custom')
        def error = assertThrows(GradleException) {
            LineageStageContracts.validateSource('java', 'demo', [deriveDirectFlows: stage])
        }
        assertTrue(error.message.contains('cannot combine replacement with unused assets'))
    }

    @Test
    void "rejects parser parameters that would bypass stage paths"() {
        def stage = new LineageStage('parseLineageSources')
        ['sourceDirectory', 'destinationDirectory', 'destinationDir'].each { name ->
            stage.parameters.clear()
            stage.parameter(name, 'other')
            def error = assertThrows(GradleException) {
                LineageStageContracts.validateSource('java', 'demo', [parseLineageSources: stage])
            }
            assertTrue(error.message.contains('use sourceDirectory or outputDirectory instead'))
        }
    }

    private static LineagePipelineExtension baseExtension(File sourceRoot) {
        def ext = new LineagePipelineExtension()
        ext.sourceRoot = sourceRoot.absolutePath
        ext.buildRoot = new File(sourceRoot, 'build/lineage').absolutePath
        ext
    }
}
