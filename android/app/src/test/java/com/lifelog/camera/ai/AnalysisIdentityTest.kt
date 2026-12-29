package com.lifelog.camera.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnalysisIdentityTest {
    @Test fun acceptsExactlyOneValidResult() {
        assertEquals("first", singleValidResult(listOf("first")) { it.isNotBlank() })
    }

    @Test fun rejectsMissingDuplicateAndInvalidResults() {
        assertNull(singleValidResult(emptyList<String>()) { it.isNotBlank() })
        assertNull(singleValidResult(listOf("first", "unexpected")) { it.isNotBlank() })
        assertNull(singleValidResult(listOf("")) { it.isNotBlank() })
    }
}
