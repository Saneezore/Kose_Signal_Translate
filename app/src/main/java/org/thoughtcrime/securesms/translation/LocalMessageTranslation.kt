/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.translation

import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ClickableSpan
import android.text.style.QuoteSpan
import android.util.LruCache
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.Keep
import androidx.core.os.ConfigurationCompat
import kotlinx.coroutines.withContext
import org.signal.core.util.concurrent.SignalDispatchers
import org.signal.core.util.dp
import org.thoughtcrime.securesms.BuildConfig
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.components.emoji.EmojiTextView
import org.thoughtcrime.securesms.components.spoiler.SpoilerAnnotation
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.database.model.databaseprotos.BodyRangeList
import java.io.File
import java.io.IOException
import java.util.WeakHashMap
import java.util.concurrent.Executors

@Keep
object LocalMessageTranslation {
  const val CHECK_INTERVAL_MS = 15_000L

  private const val MODEL = "hy-mt2-cc497fe8.gguf"
  private val worker = Executors.newSingleThreadExecutor()
  private val main = Handler(Looper.getMainLooper())

  private enum class Language(val nativeId: Int) { ENGLISH(0), SIMPLIFIED_CHINESE(1), TRADITIONAL_CHINESE(2) }

  private data class MessageKey(val threadId: Long, val id: Long, val source: String, val target: Language)
  private data class Bubble(val key: MessageKey, val original: CharSequence)

  // Main-thread state. Weak keys let recycled or discarded views be collected.
  private val bubbles = WeakHashMap<EmojiTextView, Unit>()
  private val recent = LruCache<MessageKey, String>(64)
  private val failed = LruCache<MessageKey, Unit>(64)
  private var translating = false
  private var nextAutomaticCheck = 0L

  val isAvailable: Boolean
    get() = BuildConfig.LOCAL_MESSAGE_TRANSLATION && Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "arm64-v8a"

  private fun deviceLanguage(): Language? {
    val locale = ConfigurationCompat.getLocales(Resources.getSystem().configuration)[0] ?: return null
    return when (locale.language) {
      "en" -> Language.ENGLISH
      "zh" -> when {
        locale.script == "Hant" -> Language.TRADITIONAL_CHINESE
        locale.script == "Hans" -> Language.SIMPLIFIED_CHINESE
        locale.country in setOf("HK", "MO", "TW") -> Language.TRADITIONAL_CHINESE
        else -> Language.SIMPLIFIED_CHINESE
      }
      else -> null
    }
  }

  private fun isEligible(record: MessageRecord): Boolean {
    val body = record.body
    return record.isSecure && !record.isUpdate && !record.isViewOnce && !record.isRemoteDelete && record.expiresIn == 0L &&
      body.length <= 600 && body.any { it.isLetter() } && '\uFFFC' !in body &&
      record.messageRanges?.ranges?.none { it.style == BodyRangeList.BodyRange.Style.SPOILER } != false
  }

  @JvmStatic
  fun clear(view: EmojiTextView) {
    bubbles.remove(view)
    view.setTag(R.id.local_message_translation_binding, null)
  }

  @JvmStatic
  fun decorate(view: EmojiTextView, original: CharSequence, record: MessageRecord, enabled: Boolean): CharSequence {
    clear(view)
    if (!enabled || !isAvailable || !isEligible(record) || original.isBlank() ||
      (original is Spanned && SpoilerAnnotation.getSpoilerAnnotations(original, 0, original.length).isNotEmpty())
    ) {
      return original
    }

    val local = deviceLanguage()
    val target = if (!record.isOutgoing && local != null) {
      local
    } else if (original.indices.any { Character.UnicodeScript.of(Character.codePointAt(original, it)) == Character.UnicodeScript.HAN }) {
      Language.ENGLISH
    } else {
      Language.SIMPLIFIED_CHINESE
    }
    val key = MessageKey(record.threadId, record.id, record.body.trim(), target)
    val bubble = Bubble(key, original)
    view.setTag(R.id.local_message_translation_binding, bubble)
    bubbles[view] = Unit
    recent.get(key)?.let { return withTranslation(view, original, it) }

    val action = view.context.getString(if (target == Language.ENGLISH) R.string.local_translate_to_english else R.string.local_translate_to_chinese)
    val display = SpannableStringBuilder(original).append('\n')
    val start = display.length
    display.append(action)
    display.setSpan(object : ClickableSpan() {
      override fun onClick(widget: View) {
        if (widget !is EmojiTextView || !widget.isAttachedToWindow || widget.getTag(R.id.local_message_translation_binding) !== bubble) return
        val context = widget.context.applicationContext
        if (translating) {
          Toast.makeText(context, R.string.local_translation_busy, Toast.LENGTH_SHORT).show()
          return
        }

        Toast.makeText(context, R.string.local_translation_started, Toast.LENGTH_SHORT).show()
        submit(context, key, manual = true)
      }

      override fun updateDrawState(ds: TextPaint) {
        super.updateDrawState(ds)
        ds.isUnderlineText = true
      }
    }, start, display.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    return display
  }

  /** Called by the visible conversation. Every check considers at most five database rows. */
  suspend fun translateRecent(context: Context, threadId: Long) {
    val target = deviceLanguage() ?: return
    val now = SystemClock.elapsedRealtime()
    if (translating || now < nextAutomaticCheck || context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true) return
    nextAutomaticCheck = now + CHECK_INTERVAL_MS

    val candidates = withContext(SignalDispatchers.IO) {
      MessageTable.mmsReaderFor(SignalDatabase.messages.getConversation(threadId, limit = 5, filterCollapsed = true)).use { reader ->
        generateSequence(reader::getNext)
          .filter { !it.isOutgoing && isEligible(it) }
          .map { MessageKey(it.threadId, it.id, it.body.trim(), target) }
          .toList()
      }
    }

    if (translating) return
    val next = candidates.firstOrNull { recent.get(it) == null && failed.get(it) == null } ?: return
    submit(context.applicationContext, next, manual = false)
  }

  private fun submit(context: Context, key: MessageKey, manual: Boolean) {
    translating = true
    worker.execute {
      val result = runTranslation(context, key.source, key.target)
      main.post {
        translating = false
        nextAutomaticCheck = SystemClock.elapsedRealtime() + CHECK_INTERVAL_MS
        if (result == null) {
          failed.put(key, Unit)
          if (manual) Toast.makeText(context, R.string.local_translation_failed, Toast.LENGTH_SHORT).show()
        } else {
          failed.remove(key)
          recent.put(key, result)
          for (view in bubbles.keys.toList()) {
            val bubble = view.getTag(R.id.local_message_translation_binding) as? Bubble
            if (bubble?.key == key) {
              view.setTextAsync(withTranslation(view, bubble.original, result))
            }
          }
        }
      }
    }
  }

  private fun withTranslation(view: TextView, original: CharSequence, translation: String): CharSequence {
    val display = SpannableStringBuilder(original).append('\n')
    val start = display.length
    display.append(translation)
    val stripe = if (Build.VERSION.SDK_INT >= 28) QuoteSpan(view.currentTextColor, 2.dp, 6.dp) else QuoteSpan(view.currentTextColor)
    display.setSpan(stripe, start, display.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    return display
  }

  private fun runTranslation(context: Context, source: String, target: Language): String? {
    return try {
      System.loadLibrary("signal_translation")
      val model = File(context.noBackupFilesDir, MODEL)
      if (!model.isFile) {
        val temp = File(context.noBackupFilesDir, "$MODEL.tmp")
        try {
          context.assets.open("translation/$MODEL").use { input ->
            temp.outputStream().buffered().use { output -> input.copyTo(output) }
          }
          if (!temp.renameTo(model)) throw IOException("Could not install packaged translation model")
        } finally {
          temp.delete()
        }
      }

      translateNative(model.absolutePath, source.toByteArray(Charsets.UTF_8), target.nativeId)
        ?.toString(Charsets.UTF_8)
        ?.trim()
        ?.takeIf { it.isNotEmpty() && '\uFFFD' !in it }
    } catch (_: IOException) {
      null
    } catch (_: LinkageError) {
      null
    } catch (_: SecurityException) {
      null
    }
  }

  private external fun translateNative(path: String, input: ByteArray, target: Int): ByteArray?
}
