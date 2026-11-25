package org.flowdigger.gradle.lineage

import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters

abstract class LineageAssetsValueSource implements ValueSource<String, Parameters> {
    interface Parameters extends ValueSourceParameters {
        DirectoryProperty getCacheRoot()
    }

    @Override
    String obtain() {
        LineageAssets.extractPackaged(parameters.cacheRoot.get().asFile, LineageAssets.classLoader).absolutePath
    }
}
