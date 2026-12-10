package org.flowdigger.gradle.lineage

import org.gradle.api.Project
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.gradle.api.provider.Property

/**
 * DSL accessor for default pipeline assets shipped with the plugin:
 * <pre>
 * lineagePipeline {
 *     appSticherStylesheet = defaults.file('6.stitch/xsl/call-app.xsl')
 * }
 * </pre>
 */
class LineageDefaults {
    private final Project project
    private LineageAssets assets
    final Property<String> xirOutputFormat

    LineageDefaults(Project project) {
        this.project = project
        xirOutputFormat = project.objects.property(String)
    }

    synchronized LineageAssets getAssets() {
        if (assets == null) {
            assets = LineageAssets.create(project)
        }
        assets
    }

    Provider<RegularFile> file(String logicalPath) {
        project.layout.file(project.providers.provider { getAssets().file(logicalPath) })
    }

    Provider<Directory> dir(String logicalPath) {
        project.layout.dir(project.providers.provider { getAssets().dir(logicalPath) })
    }

    List<String> list() {
        getAssets().list()
    }
}
