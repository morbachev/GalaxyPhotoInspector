package com.morbee.galaxyphotoinspector.data.copy

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class CopyTreeRelationEvaluatorTest {
    @Test
    fun sameTreeIsRejectedWithoutProviderQuery() = runTest {
        var calls = 0
        val evaluator = CopyTreeRelationEvaluator { _, _ ->
            calls++
            ChildDocumentRelation.NO
        }

        val relation = evaluator.evaluate(endpoint("primary:DCIM"), endpoint("primary:DCIM"))

        assertEquals(CopyTreeRelation.SAME, relation)
        assertEquals(0, calls)
    }

    @Test
    fun sourceChildAndDestinationChildUseProviderAnswers() = runTest {
        val source = endpoint("primary:DCIM")
        val destination = endpoint("primary:DCIM/Export")
        val sourceParent = CopyTreeRelationEvaluator { parent, child ->
            if (parent == source && child == destination) {
                ChildDocumentRelation.YES
            } else {
                ChildDocumentRelation.NO
            }
        }
        val destinationParent = CopyTreeRelationEvaluator { parent, child ->
            if (parent == destination && child == source) {
                ChildDocumentRelation.YES
            } else {
                ChildDocumentRelation.NO
            }
        }

        assertEquals(
            CopyTreeRelation.SOURCE_CONTAINS_DESTINATION,
            sourceParent.evaluate(source, destination),
        )
        assertEquals(
            CopyTreeRelation.DESTINATION_CONTAINS_SOURCE,
            destinationParent.evaluate(source, destination),
        )
    }

    @Test
    fun siblingTreesAreDisjointOnlyAfterBothProviderChecks() = runTest {
        var calls = 0
        val evaluator = CopyTreeRelationEvaluator { _, _ ->
            calls++
            ChildDocumentRelation.NO
        }

        val relation = evaluator.evaluate(
            endpoint("primary:DCIM/Camera"),
            endpoint("primary:Pictures/Export"),
        )

        assertEquals(CopyTreeRelation.DISJOINT, relation)
        assertEquals(2, calls)
    }

    @Test
    fun differentExactVolumesAreDisjointWithoutLexicalFallback() = runTest {
        var calls = 0
        val evaluator = CopyTreeRelationEvaluator { _, _ ->
            calls++
            ChildDocumentRelation.NO
        }

        val relation = evaluator.evaluate(endpoint("primary:DCIM"), endpoint("1234-ABCD:Export"))

        assertEquals(CopyTreeRelation.DISJOINT, relation)
        assertEquals(0, calls)
    }

    @Test
    fun providerErrorAndProviderMismatchFailClosed() = runTest {
        val failing = CopyTreeRelationEvaluator { _, _ -> error("provider failure") }
        val mismatchedProvider = endpoint("primary:Export", authority = "other.provider")

        assertEquals(
            CopyTreeRelation.UNKNOWN,
            failing.evaluate(endpoint("primary:DCIM"), endpoint("primary:Export")),
        )
        assertEquals(
            CopyTreeRelation.UNKNOWN,
            failing.evaluate(endpoint("primary:DCIM"), mismatchedProvider),
        )
    }

    @Test
    fun providerUnknownNeverBecomesDisjoint() = runTest {
        var calls = 0
        val evaluator = CopyTreeRelationEvaluator { _, _ ->
            calls++
            ChildDocumentRelation.UNKNOWN
        }

        val relation = evaluator.evaluate(
            endpoint("primary:DCIM/Camera"),
            endpoint("primary:Pictures/Export"),
        )

        assertEquals(CopyTreeRelation.UNKNOWN, relation)
        assertEquals(1, calls)
    }

    @Test
    fun whitespaceAndTrailingSlashAreNotCanonicalized() = runTest {
        val seen = mutableListOf<Pair<String, String>>()
        val evaluator = CopyTreeRelationEvaluator { parent, child ->
            seen += parent.documentId to child.documentId
            ChildDocumentRelation.NO
        }

        val relation = evaluator.evaluate(
            endpoint("primary:DCIM/"),
            endpoint("primary:DCIM "),
        )

        assertEquals(CopyTreeRelation.DISJOINT, relation)
        assertEquals(
            listOf(
                "primary:DCIM/" to "primary:DCIM ",
                "primary:DCIM " to "primary:DCIM/",
            ),
            seen,
        )
    }
}

private fun endpoint(
    documentId: String,
    authority: String = "com.android.externalstorage.documents",
) = CopyTreeEndpoint(
    authority = authority,
    treeUri = "content://$authority/tree/$documentId",
    documentId = documentId,
)
