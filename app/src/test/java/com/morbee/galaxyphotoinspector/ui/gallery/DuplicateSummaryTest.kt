package com.morbee.galaxyphotoinspector.ui.gallery

import com.morbee.galaxyphotoinspector.domain.model.DuplicateCandidateGroup
import com.morbee.galaxyphotoinspector.domain.model.DuplicateCandidates
import org.junit.Assert.assertEquals
import org.junit.Test

class DuplicateSummaryTest {
    @Test
    fun overviewTotalIsTheSumOfEveryCategoryShownByTheListFilters() {
        val emptyGroup = DuplicateCandidateGroup(emptyList())
        val candidates = DuplicateCandidates(
            filenameCandidates = List(2) { emptyGroup },
            exactSizeCandidates = List(3) { emptyGroup },
            highConfidenceCandidates = List(5) { emptyGroup },
        )

        assertEquals(10, candidates.totalCandidateGroupCount())
    }
}
