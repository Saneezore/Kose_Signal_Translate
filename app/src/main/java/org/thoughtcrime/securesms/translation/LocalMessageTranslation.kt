/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.translation

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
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
import org.signal.core.util.dp
import org.thoughtcrime.securesms.BuildConfig
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.components.spoiler.SpoilerAnnotation
import org.thoughtcrime.securesms.database.model.MessageRecord
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

@Keep
object LocalMessageTranslation {
  private const val MODEL = "hy-mt2-cc497fe8.gguf"
  private val worker = Executors.newSingleThreadExecutor()
  private val main = Handler(Looper.getMainLooper())

  // Accessed exclusively on the main thread. Keep translations out of the message database.
  private data class MessageKey(val id: Long, val isMms: Boolean, val source: String)
  private val recent = LruCache<MessageKey, String>(32)
  private var translating = false

  @JvmStatic
  fun clear(view: TextView) {
    view.setTag(R.id.local_message_translation_binding, null)
  }

  @JvmStatic
  fun decorate(view: TextView, original: CharSequence, record: MessageRecord, enabled: Boolean): CharSequence {
    clear(view)
    if (!enabled || !BuildConfig.LOCAL_MESSAGE_TRANSLATION || Build.SUPPORTED_64_BIT_ABIS.firstOrNull() != "arm64-v8a" ||
      !record.isSecure || record.isUpdate || record.isViewOnce || record.isRemoteDelete || record.expiresIn > 0 || original.isBlank() || original.length > 600 ||
      (original is Spanned && SpoilerAnnotation.getSpoilerAnnotations(original, 0, original.length).isNotEmpty())
    ) {
      return original
    }

    // Han script takes precedence in mixed messages. ASCII-only names and short replies
    // are ambiguous, so the action shows the target before starting inference.
    val toEnglish = original.indices.any { Character.UnicodeScript.of(Character.codePointAt(original, it)) == Character.UnicodeScript.HAN }
    if (!toEnglish && original.none { it in 'a'..'z' || it in 'A'..'Z' }) return original

    val key = MessageKey(record.id, record.isMms, original.toString())
    recent.get(key)?.let { return withTranslation(view, original, it) }

    val binding = Any()
    view.setTag(R.id.local_message_translation_binding, binding)
    val action = view.context.getString(if (toEnglish) R.string.local_translate_to_english else R.string.local_translate_to_chinese)
    val display = SpannableStringBuilder(original).append('\n')
    val start = display.length
    display.append(action)
    display.setSpan(object : ClickableSpan() {
      override fun onClick(widget: View) {
        if (widget !== view || !view.isAttachedToWindow || view.getTag(R.id.local_message_translation_binding) !== binding) return
        if (translating) {
          Toast.makeText(view.context, R.string.local_translation_busy, Toast.LENGTH_SHORT).show()
          return
        }

        val context = view.context.applicationContext
        val target = WeakReference(view)
        val originalBody = SpannableStringBuilder(original)
        translating = true
        Toast.makeText(context, R.string.local_translation_started, Toast.LENGTH_SHORT).show()
        worker.execute {
          val result = runTranslation(context, key.source, toEnglish)
          main.post {
            translating = false
            if (result != null) recent.put(key, result)
            val boundView = target.get()
            if (boundView != null && boundView.isAttachedToWindow && boundView.getTag(R.id.local_message_translation_binding) === binding) {
              if (result == null) {
                Toast.makeText(context, R.string.local_translation_failed, Toast.LENGTH_SHORT).show()
              } else {
                boundView.text = withTranslation(boundView, originalBody, result)
              }
            }
          }
        }
      }

      override fun updateDrawState(ds: TextPaint) {
        super.updateDrawState(ds)
        ds.isUnderlineText = true
      }
    }, start, display.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    return display
  }

  private fun withTranslation(view: TextView, original: CharSequence, translation: String): CharSequence {
    val display = SpannableStringBuilder(original).append('\n')
    val start = display.length
    display.append(translation)
    val stripe = if (Build.VERSION.SDK_INT >= 28) QuoteSpan(view.currentTextColor, 2.dp, 6.dp) else QuoteSpan(view.currentTextColor)
    display.setSpan(stripe, start, display.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    return display
  }

  private fun runTranslation(context: Context, source: String, toEnglish: Boolean): String? {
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

      translateNative(model.absolutePath, source.toByteArray(Charsets.UTF_8), toEnglish)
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

  private external fun translateNative(path: String, input: ByteArray, toEnglish: Boolean): ByteArray?
}
