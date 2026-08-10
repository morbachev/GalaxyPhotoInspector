package com.morbee.galaxyphotoinspector.ui.gallery

internal enum class GalleryView {
    OVERVIEW,
    MOTION,
    MOTION_DIAGNOSTIC,
    COMPRESSION,
    DUPLICATE_GROUPS,
    DUPLICATE_DETAIL,
}

/** Internal destination policy used only by Android's system/gesture Back dispatcher. */
internal fun GalleryView.backDestination(deletionControlsLocked: Boolean): GalleryView {
    if (deletionControlsLocked) return this
    return when (this) {
        GalleryView.MOTION_DIAGNOSTIC -> GalleryView.MOTION
        GalleryView.DUPLICATE_DETAIL -> GalleryView.DUPLICATE_GROUPS
        GalleryView.MOTION,
        GalleryView.COMPRESSION,
        GalleryView.DUPLICATE_GROUPS,
        -> GalleryView.OVERVIEW
        GalleryView.OVERVIEW -> GalleryView.OVERVIEW
    }
}
