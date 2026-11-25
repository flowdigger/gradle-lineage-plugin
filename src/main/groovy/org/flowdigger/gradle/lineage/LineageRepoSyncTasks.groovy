package org.flowdigger.gradle.lineage

import org.gradle.api.Project

class LineageRepoSyncTasks {
    static void register(Project project, Map<String, Object> cfg) {
        def repos = (cfg.repos ?: []) as List<Map<String, Object>>
        repos.each { repo ->
            def taskSuffix = LineageTaskNames.toTaskSuffix(repo.name.toString())
            project.tasks.register("syncLineageRepo${taskSuffix}", SyncLineageRepoTask) { task ->
                task.group = "lineage"
                task.description = "Clone or update lineage source repo ${repo.uri} at ref ${repo.ref}."
                task.repoName.set(repo.name.toString())
                task.repoUri.set(repo.uri.toString())
                task.repoRef.set(repo.ref.toString())
                task.refSource.set((repo.refSource ?: 'repo.ref').toString())
                task.checkoutDirectory.set(project.file(repo.directory.toString()))
            }
        }

        project.tasks.register("syncLineageRepos") {
            group = "lineage"
            description = "Clone or update all configured lineage source repositories."
            dependsOn(repos.collect { "syncLineageRepo${LineageTaskNames.toTaskSuffix(it.name.toString())}" })
        }
    }
}
