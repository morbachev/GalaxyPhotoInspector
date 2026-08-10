package com.morbee.galaxyphotoinspector.domain.analysis

import com.morbee.galaxyphotoinspector.domain.model.DeviceIdentity
import com.morbee.galaxyphotoinspector.domain.model.FolderInspection
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoDiagnostic
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.TreeReference

fun interface PhotoContentAnalyzer {
    suspend fun analyze(photo: PhotoMetadata, currentDevice: DeviceIdentity): PhotoMetadata
}

fun interface MotionPhotoDiagnosticAnalyzer {
    suspend fun diagnose(photo: PhotoMetadata, selectedTree: TreeReference): MotionPhotoDiagnostic
}

interface AnalysisCache {
    suspend fun load(tree: TreeReference): FolderInspection?

    suspend fun replace(tree: TreeReference, inspection: FolderInspection)

    suspend fun clear()
}
