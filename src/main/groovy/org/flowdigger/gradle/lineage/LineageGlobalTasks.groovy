package org.flowdigger.gradle.lineage

import org.gradle.api.Project
import org.gradle.api.tasks.Delete

import java.nio.file.Files

class LineageGlobalTasks {
    static void register(Project project, LineagePipelineExtension ext) {
        def lineageRoot = project.file(LineageConfigResolver.resolveBuildRoot(project, ext))
        def parseRoot = new File(lineageRoot, '1.parse')
        project.tasks.named("clean") { cleanTask ->
            cleanTask.description = "Clean project build outputs and lineage stages 2..9 while preserving 1.parse artifacts."
            cleanTask.outputs.upToDateWhen { false }
            cleanTask.delete(project.provider {
                lineageRoot.listFiles()?.findAll { it.isDirectory() && it.name != '1.parse' } ?: []
            })
            cleanTask.doFirst { Delete task ->
                task.setDelete(task.targetFiles.files.collectMany { LineageGlobalTasks.deletionTarget(it, parseRoot) })
            }
        }

        project.tasks.register("cleanAllLineage", Delete) {
            group = "build"
            description = "Remove complete lineage build root including 1.parse."
            delete(lineageRoot)
        }

        project.tasks.named("build") {
            dependsOn("publishLineage")
        }
    }

    static List<File> deletionTarget(File target, File preserved) {
        def targetPath = target.canonicalFile.toPath()
        def preservedPath = preserved.canonicalFile.toPath()
        if (targetPath.startsWith(preservedPath)) {
            return []
        }
        if (preservedPath.startsWith(targetPath) && target.isDirectory() && !Files.isSymbolicLink(target.toPath())) {
            return (target.listFiles() ?: []).collectMany { deletionTarget(it, preserved) }
        }
        [target]
    }
}
