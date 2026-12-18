/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.translation

import java.util.Locale

internal class TranslationLanguage(val tag: String, val name: String, val nativeName: String) {
  fun label(ui: Locale): String {
    val locale = Locale.forLanguageTag(tag)
    val localized = locale.getDisplayName(ui).takeUnless { it.isBlank() || it.substringBefore(' ') == locale.language } ?: name
    return if (nativeName.equals(localized, ignoreCase = true)) nativeName else "$nativeName — $localized"
  }

  // A script check can skip obvious mismatches without loading a language detector.
  private val expectedScript by lazy {
    val scripts = when (tag) {
      "zh-Hans", "zh-Hant", "yue" -> "Han"
      "ja" -> "Han|Hiragana|Katakana"
      "ko" -> "Hangul|Han"
      "ar", "fa", "ur", "kk-Arab", "ug", "ckb", "ps" -> "Arabic"
      "ru", "uk", "bg", "mk", "be", "ky", "tg", "tt", "ba", "mn-Cyrl", "kk-Cyrl" -> "Cyrillic"
      "sr", "uz", "az" -> "Cyrillic|Latin"
      "he", "yi" -> "Hebrew"
      "hi", "mr", "ne", "sa" -> "Devanagari"
      "sd" -> "Arabic|Devanagari"
      "pa" -> "Gurmukhi|Arabic"
      "bn", "as" -> "Bengali"
      "el" -> "Greek"
      "bo" -> "Tibetan"
      "mn-Mong" -> "Mongolian"
      "th" -> "Thai"
      "km" -> "Khmer"
      "my" -> "Myanmar"
      "gu" -> "Gujarati"
      "te" -> "Telugu"
      "ta" -> "Tamil"
      "si" -> "Sinhala"
      "or" -> "Oriya"
      "kn" -> "Kannada"
      "ml" -> "Malayalam"
      "lo" -> "Lao"
      "hy" -> "Armenian"
      "ka" -> "Georgian"
      "am" -> "Ethiopic"
      else -> "Latin"
    }
    Regex(scripts.split('|').joinToString("|") { "\\p{script=$it}" })
  }

  fun matches(text: String) = expectedScript.containsMatchIn(text)
}

// Tencent Hy-MT3 language table. Use Android locale tags for script variants.
// The first ten form the compact picker. Native names also work on older Android releases.
internal object TranslationLanguages {
  const val SHORTLIST_SIZE = 10
  val all = listOf(
    TranslationLanguage("zh-Hans", "Simplified Chinese", "中文（简体）"),
    TranslationLanguage("zh-Hant", "Traditional Chinese", "中文（繁體）"),
    TranslationLanguage("en", "English", "English"),
    TranslationLanguage("ja", "Japanese", "日本語"),
    TranslationLanguage("ko", "Korean", "한국어"),
    TranslationLanguage("es", "Spanish", "español"),
    TranslationLanguage("fr", "French", "français"),
    TranslationLanguage("de", "German", "Deutsch"),
    TranslationLanguage("pt", "Portuguese", "português"),
    TranslationLanguage("ar", "Arabic", "العربية"),
    TranslationLanguage("af", "Afrikaans", "Afrikaans"),
    TranslationLanguage("sq", "Albanian", "shqip"),
    TranslationLanguage("am", "Amharic", "አማርኛ"),
    TranslationLanguage("kk-Arab", "Arabic Kazakh", "قازاق ٴتىلى (توتە جازۋ)"),
    TranslationLanguage("hy", "Armenian", "հայերեն"),
    TranslationLanguage("as", "Assamese", "অসমীয়া"),
    TranslationLanguage("az", "Azerbaijani", "azərbaycan"),
    TranslationLanguage("ba", "Bashkir", "башҡорт теле"),
    TranslationLanguage("eu", "Basque", "euskara"),
    TranslationLanguage("be", "Belarusian", "беларуская"),
    TranslationLanguage("bn", "Bengali", "বাংলা"),
    TranslationLanguage("bg", "Bulgarian", "български"),
    TranslationLanguage("my", "Burmese", "မြန်မာ"),
    TranslationLanguage("yue", "Cantonese", "粵語"),
    TranslationLanguage("ca", "Catalan", "català"),
    TranslationLanguage("ceb", "Cebuano", "Sinugbuanong Binisaya"),
    TranslationLanguage("ckb", "Central Kurdish", "کوردیی ناوەندی"),
    TranslationLanguage("hr", "Croatian", "hrvatski"),
    TranslationLanguage("kk-Cyrl", "Cyrillic Kazakh", "қазақ тілі (кирилл жазуы)"),
    TranslationLanguage("mn-Cyrl", "Cyrillic Mongolian", "монгол (кирилл)"),
    TranslationLanguage("cs", "Czech", "čeština"),
    TranslationLanguage("da", "Danish", "dansk"),
    TranslationLanguage("nl", "Dutch", "Nederlands"),
    TranslationLanguage("eo", "Esperanto", "Esperanto"),
    TranslationLanguage("et", "Estonian", "eesti"),
    TranslationLanguage("fil", "Filipino", "Filipino"),
    TranslationLanguage("fi", "Finnish", "suomi"),
    TranslationLanguage("gl", "Galician", "galego"),
    TranslationLanguage("ka", "Georgian", "ქართული"),
    TranslationLanguage("el", "Greek", "Ελληνικά"),
    TranslationLanguage("gu", "Gujarati", "ગુજરાતી"),
    TranslationLanguage("ht", "Haitian Creole", "Kreyòl ayisyen"),
    TranslationLanguage("he", "Hebrew", "עברית"),
    TranslationLanguage("hi", "Hindi", "हिन्दी"),
    TranslationLanguage("hu", "Hungarian", "magyar"),
    TranslationLanguage("is", "Icelandic", "íslenska"),
    TranslationLanguage("id", "Indonesian", "Bahasa Indonesia"),
    TranslationLanguage("ga", "Irish", "Gaeilge"),
    TranslationLanguage("it", "Italian", "italiano"),
    TranslationLanguage("jv", "Javanese", "Jawa"),
    TranslationLanguage("kn", "Kannada", "ಕನ್ನಡ"),
    TranslationLanguage("km", "Khmer", "ខ្មែរ"),
    TranslationLanguage("ku", "Kurdish", "kurdî (kurmancî)"),
    TranslationLanguage("ky", "Kyrgyz", "кыргызча"),
    TranslationLanguage("lo", "Lao", "ລາວ"),
    TranslationLanguage("lv", "Latvian", "latviešu"),
    TranslationLanguage("lt", "Lithuanian", "lietuvių"),
    TranslationLanguage("lb", "Luxembourgish", "Lëtzebuergesch"),
    TranslationLanguage("mk", "Macedonian", "македонски"),
    TranslationLanguage("mg", "Malagasy", "Malagasy"),
    TranslationLanguage("ms", "Malay", "Melayu"),
    TranslationLanguage("ml", "Malayalam", "മലയാളം"),
    TranslationLanguage("mt", "Maltese", "Malti"),
    TranslationLanguage("mr", "Marathi", "मराठी"),
    TranslationLanguage("ne", "Nepali", "नेपाली"),
    TranslationLanguage("nb", "Norwegian", "norsk bokmål"),
    TranslationLanguage("nn", "Norwegian Nynorsk", "norsk nynorsk"),
    TranslationLanguage("or", "Odia", "ଓଡ଼ିଆ"),
    TranslationLanguage("ps", "Pashto", "پښتو"),
    TranslationLanguage("fa", "Persian", "فارسی"),
    TranslationLanguage("pl", "Polish", "polski"),
    TranslationLanguage("pa", "Punjabi", "ਪੰਜਾਬੀ"),
    TranslationLanguage("ro", "Romanian", "română"),
    TranslationLanguage("ru", "Russian", "русский"),
    TranslationLanguage("sa", "Sanskrit", "संस्कृत भाषा"),
    TranslationLanguage("gd", "Scottish Gaelic", "Gàidhlig"),
    TranslationLanguage("sr", "Serbian", "српски"),
    TranslationLanguage("sd", "Sindhi", "سنڌي"),
    TranslationLanguage("si", "Sinhala", "සිංහල"),
    TranslationLanguage("sk", "Slovak", "slovenčina"),
    TranslationLanguage("sl", "Slovenian", "slovenščina"),
    TranslationLanguage("so", "Somali", "Soomaali"),
    TranslationLanguage("su", "Sundanese", "Basa Sunda"),
    TranslationLanguage("sw", "Swahili", "Kiswahili"),
    TranslationLanguage("sv", "Swedish", "svenska"),
    TranslationLanguage("tg", "Tajik", "тоҷикӣ"),
    TranslationLanguage("ta", "Tamil", "தமிழ்"),
    TranslationLanguage("tt", "Tatar", "татар"),
    TranslationLanguage("te", "Telugu", "తెలుగు"),
    TranslationLanguage("th", "Thai", "ไทย"),
    TranslationLanguage("bo", "Tibetan", "བོད་སྐད་"),
    TranslationLanguage("mn-Mong", "Traditional Mongolian", "ᠮᠣᠩᠭᠣᠯ ᠪᠢᠴᠢᠭ"),
    TranslationLanguage("tr", "Turkish", "Türkçe"),
    TranslationLanguage("tk", "Turkmen", "türkmen dili"),
    TranslationLanguage("uk", "Ukrainian", "українська"),
    TranslationLanguage("ur", "Urdu", "اردو"),
    TranslationLanguage("ug", "Uyghur", "ئۇيغۇرچە"),
    TranslationLanguage("uz", "Uzbek", "o‘zbek"),
    TranslationLanguage("vi", "Vietnamese", "Tiếng Việt"),
    TranslationLanguage("war", "Waray", "Winaray"),
    TranslationLanguage("cy", "Welsh", "Cymraeg"),
    TranslationLanguage("yi", "Yiddish", "ייִדיש"),
  )
  private val byTag = all.associateBy { it.tag }

  fun find(tag: String?) = byTag[tag]

  fun device(locale: Locale): TranslationLanguage? {
    val tag = when (val language = locale.language) {
      "zh" -> when {
        locale.script == "Hant" -> "zh-Hant"
        locale.script == "Hans" -> "zh-Hans"
        locale.country in setOf("HK", "MO", "TW") -> "zh-Hant"
        else -> "zh-Hans"
      }
      "kk", "mn" -> {
        val variant = if (language == "kk") "Arab" else "Mong"
        if (locale.script == variant || (locale.script.isEmpty() && locale.country == "CN")) "$language-$variant" else "$language-Cyrl"
      }
      "iw" -> "he"
      "in" -> "id"
      "ji" -> "yi"
      "tl" -> "fil"
      "no" -> "nb"
      else -> language
    }
    return find(tag)
  }

  fun defaultSource(target: TranslationLanguage) = when (target.tag) {
    "en" -> find("zh-Hans")
    "zh-Hans", "zh-Hant" -> find("en")
    else -> null
  }
}
