/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TranslationLanguageTest {
  @Test
  fun shortlistAndExpandedListAreDistinct() {
    val languages = TranslationLanguages.all
    assertEquals(102, languages.size)
    assertEquals(102, languages.map { it.tag }.distinct().size)
    assertEquals(
      listOf("zh-Hans", "zh-Hant", "en", "ja", "ko", "es", "fr", "de", "pt", "ar"),
      languages.take(TranslationLanguages.SHORTLIST_SIZE).map { it.tag }
    )
    for (language in languages) {
      assertEquals(language, TranslationLanguages.device(Locale.forLanguageTag(language.tag)))
      assertTrue(language.label(Locale.ENGLISH).startsWith(language.nativeName))
      assertTrue(language.tag, language.matches(language.nativeName))
    }
  }

  @Test
  fun deviceLocalesRespectScriptsAndAliases() {
    fun target(tag: String) = TranslationLanguages.device(Locale.forLanguageTag(tag))?.tag
    assertEquals("zh-Hant", target("zh-HK"))
    assertEquals("zh-Hans", target("zh-Hans-TW"))
    assertEquals("zh-Hans", target("zh-CN"))
    assertEquals("kk-Arab", target("kk-CN"))
    assertEquals("mn-Cyrl", target("mn-MN"))
    assertEquals("fil", target("tl-PH"))
    assertNull(target("und"))
  }

  @Test
  fun automaticTranslationChecksScriptAndKeepsChineseEnglishDefaults() {
    val english = TranslationLanguages.device(Locale.ENGLISH)!!
    val chinese = TranslationLanguages.defaultSource(english)!!
    assertEquals(english, TranslationLanguages.defaultSource(chinese))
    assertNull(TranslationLanguages.defaultSource(TranslationLanguages.device(Locale.GERMAN)!!))
    assertTrue(chinese.matches("今天 OK"))
    assertFalse(chinese.matches("OK"))
    assertFalse(english.matches("你好"))
    assertTrue(TranslationLanguages.find("ja")!!.matches("はい"))
    assertTrue(TranslationLanguages.find("de")!!.matches("Guten Tag"))
    assertFalse(TranslationLanguages.find("ar")!!.matches("123"))
    assertEquals("English", english.label(Locale.ENGLISH))
    assertEquals("Deutsch — German", TranslationLanguages.find("de")!!.label(Locale.ENGLISH))
  }
}
