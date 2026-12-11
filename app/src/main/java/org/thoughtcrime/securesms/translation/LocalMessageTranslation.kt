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
import android.graphics.drawable.GradientDrawable
import android.os.Process
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.QuoteSpan
import android.util.LruCache
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.Keep
import androidx.core.os.ConfigurationCompat
import kotlinx.coroutines.CompletableDeferred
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
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

@Keep
object LocalMessageTranslation {
  private const val MODEL = "hy-mt3-bae6e591.gguf"
  private const val PREVIOUS_MODEL = "hy-mt2-cc497fe8.gguf"
  private val worker = ScheduledThreadPoolExecutor(1) { task ->
    Thread({
      Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
      task.run()
    }, "SignalTranslation")
  }.apply { removeOnCancelPolicy = true }
  private var unload: ScheduledFuture<*>? = null
  private val main = Handler(Looper.getMainLooper())

  private enum class Language(val nativeId: Int) { ENGLISH(0), SIMPLIFIED_CHINESE(1), TRADITIONAL_CHINESE(2) }

  // Compiled once. Mixed-script messages qualify in either direction.
  private val han = Regex("""\p{script=Han}""")
  private val latin = Regex("""\p{script=Latin}""")

  private data class MessageKey(val threadId: Long, val id: Long, val source: String, val target: Language)
  private class Bubble(val key: MessageKey, val original: CharSequence, val container: View) : View.OnLayoutChangeListener {
    private var tint: GradientDrawable? = null

    fun highlight() {
      if (tint != null) return
      val overlay = GradientDrawable().apply {
        setColor(0x4437c998)
        cornerRadius = 14.dp.toFloat()
        setBounds(0, 0, container.width, container.height)
      }
      tint = overlay
      container.overlay.add(overlay)
      container.addOnLayoutChangeListener(this)
    }

    override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, oldL: Int, oldT: Int, oldR: Int, oldB: Int) {
      tint?.setBounds(0, 0, v.width, v.height)
    }

    fun restore() {
      val overlay = tint ?: return
      container.removeOnLayoutChangeListener(this)
      container.overlay.remove(overlay)
      tint = null
    }
  }

  // Main-thread state. Weak keys let recycled or discarded views be collected.
  private val bubbles = WeakHashMap<EmojiTextView, Unit>()
  private val recent = LruCache<MessageKey, String>(64)
  private val failed = LruCache<MessageKey, Unit>(64)
  private var pendingTap: Pair<MessageKey, WeakReference<EmojiTextView>>? = null
  private var active: MessageKey? = null
  private var completion: CompletableDeferred<Unit>? = null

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
    return !record.isOutgoing && record.isSecure && !record.isUpdate && !record.isViewOnce && !record.isRemoteDelete && record.expiresIn == 0L &&
      body.length <= 600 && body.indices.any { Character.isLetter(body.codePointAt(it)) } && '\uFFFC' !in body &&
      record.messageRanges?.ranges?.none { it.style == BodyRangeList.BodyRange.Style.SPOILER } != false
  }

  @JvmStatic
  fun clear(view: EmojiTextView) {
    (view.getTag(R.id.local_message_translation_binding) as? Bubble)?.restore()
    bubbles.remove(view)
    view.setTag(R.id.local_message_translation_binding, null)
  }

  @JvmStatic
  fun decorate(view: EmojiTextView, container: View, original: CharSequence, record: MessageRecord, enabled: Boolean): CharSequence {
    clear(view)
    if (!enabled || !isAvailable || !isEligible(record) || original.isBlank() ||
      (original is Spanned && SpoilerAnnotation.getSpoilerAnnotations(original, 0, original.length).isNotEmpty())
    ) {
      return original
    }

    val target = deviceLanguage() ?: return original
    val key = MessageKey(record.threadId, record.id, record.body.trim(), target)
    val bubble = Bubble(key, original, container)
    view.setTag(R.id.local_message_translation_binding, bubble)
    bubbles[view] = Unit
    if (key == active) bubble.highlight()
    return recent.get(key)?.let { withTranslation(view, original, it) } ?: original
  }

  @JvmStatic
  fun translateTapped(view: EmojiTextView): Boolean {
    val bubble = view.getTag(R.id.local_message_translation_binding) as? Bubble ?: return false
    if (recent.get(bubble.key) != null) return false
    if (active == null) {
      submit(view.context.applicationContext, bubble.key, manual = true)
    } else if (active != bubble.key) {
      pendingTap = bubble.key to WeakReference(view)
      Toast.makeText(view.context, R.string.local_translation_queued, Toast.LENGTH_SHORT).show()
    }
    return true
  }

  suspend fun translateRecent(context: Context, threadId: Long, visible: () -> Boolean) {
    val target = deviceLanguage() ?: return
    val power = context.getSystemService(PowerManager::class.java)
    if (!visible() || power?.isPowerSaveMode == true) return
    val sourceScript = if (target == Language.ENGLISH) han else latin
    val candidates = withContext(SignalDispatchers.IO) {
      MessageTable.mmsReaderFor(SignalDatabase.messages.getConversation(threadId, limit = 5, filterCollapsed = true, incomingOnly = true)).use { reader ->
        generateSequence(reader::getNext)
          .filter { isEligible(it) && sourceScript.containsMatchIn(it.body) }
          .map { MessageKey(it.threadId, it.id, it.body.trim(), target) }
          .toList()
      }
    }

    for (key in candidates) {
      while (active != null) completion?.await()
      if (!visible() || power?.isPowerSaveMode == true) return
      if (recent.get(key) == null && failed.get(key) == null) submit(context, key, manual = false).await()
    }
  }

  private fun submit(context: Context, key: MessageKey, manual: Boolean): CompletableDeferred<Unit> {
    val done = CompletableDeferred<Unit>()
    completion = done
    active = key
    for (view in bubbles.keys.toList()) {
      val bubble = view.getTag(R.id.local_message_translation_binding) as? Bubble
      if (bubble?.key == key) bubble.highlight()
    }
    worker.execute {
      unload?.cancel(false)
      val result = runTranslation(context, key.source, key.target)
      unload = worker.schedule({
        if (nativeLoaded) releaseNativeModel()
      }, 20, TimeUnit.SECONDS)
      main.post {
        active = null
        completion = null
        if (result == null) {
          failed.put(key, Unit)
          if (manual) Toast.makeText(context, R.string.local_translation_failed, Toast.LENGTH_SHORT).show()
        } else {
          failed.remove(key)
          recent.put(key, result)
        }
        for (view in bubbles.keys.toList()) {
          val bubble = view.getTag(R.id.local_message_translation_binding) as? Bubble
          if (bubble?.key == key) {
            bubble.restore()
            if (result != null) view.setTextAsync(withTranslation(view, bubble.original, result))
          }
        }
        val tapped = pendingTap
        pendingTap = null
        if (tapped != null) {
          val view = tapped.second.get()
          val bubble = view?.getTag(R.id.local_message_translation_binding) as? Bubble
          if (view != null && view.isShown && view.isAttachedToWindow && bubble?.key == tapped.first) {
            submit(context, tapped.first, manual = true)
          }
        }
        done.complete(Unit)
      }
    }
    return done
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
      if (!nativeLoaded) {
        System.loadLibrary("signal_translation")
        nativeLoaded = true
      }
      val model = File(context.noBackupFilesDir, MODEL)
      if (!model.isFile) {
        val temp = File(context.noBackupFilesDir, "$MODEL.tmp")
        try {
          context.assets.open("translation/$MODEL").use { input ->
            temp.outputStream().buffered().use { output -> input.copyTo(output) }
          }
          if (!temp.renameTo(model)) throw IOException("Could not install packaged translation model")
          File(context.noBackupFilesDir, PREVIOUS_MODEL).delete()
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

  private var nativeLoaded = false // Accessed only on the inference worker.
  private external fun releaseNativeModel()
  private external fun translateNative(path: String, input: ByteArray, target: Int): ByteArray?
}
