package org.thoughtcrime.securesms.translation

private val releaseTag = Regex("""v?([0-9]+\.[0-9]+\.[0-9]+)(?:-build-[0-9]+\.[0-9]+\.[0-9]+)?""")

internal fun newerTranslateRelease(tag: String?, installed: String, dismissed: String?): String? {
  fun version(value: String): List<Int>? {
    val numbers = releaseTag.matchEntire(value)?.groupValues?.get(1) ?: return null
    return numbers.split('.').map { it.toIntOrNull() ?: return null }
  }

  val latest = version(tag ?: return null) ?: return null
  val current = version(installed) ?: return null
  if (dismissed != null && latest == version(dismissed)) return null
  val difference = latest.indices.firstOrNull { latest[it] != current[it] } ?: return null
  return tag.takeIf { latest[difference] > current[difference] }
}
