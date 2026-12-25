package org.thoughtcrime.securesms.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TranslateReleaseTest {
  @Test
  fun comparesVersionsNumerically() {
    for (tag in listOf("v0.2.10", "v0.10.0", "v1.0.0", "v0.3.0-build-8.40.1")) {
      assertEquals(tag, newerTranslateRelease(tag, "v0.2.9", null))
    }
    for (tag in listOf(null, "v0.2.9", "v0.2.9-build-8.40.1", "v0.1.99", "v0.3.0-beta", "invalid", "v999999999999.0.0")) {
      assertNull(newerTranslateRelease(tag, "v0.2.9", null))
    }
  }

  @Test
  fun dismissalAppliesToOneForkVersion() {
    assertNull(newerTranslateRelease("v0.3.0-build-8.40.1", "v0.2.1", "v0.3.0"))
    assertEquals("v0.3.1", newerTranslateRelease("v0.3.1", "v0.2.1", "v0.3.0"))
  }
}
