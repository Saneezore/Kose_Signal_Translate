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
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.asLiveData
import androidx.lifecycle.switchMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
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
import org.thoughtcrime.securesms.database.model.ThreadWithRecipient
import org.thoughtcrime.securesms.database.model.databaseprotos.BodyRangeList
import org.thoughtcrime.securesms.keyvalue.SignalStore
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

  private data class MessageKey(val threadId: Long, val id: Long, val source: String, val from: TranslationLanguage?, val target: TranslationLanguage)
  private class Result(val text: String, var hidden: Boolean = false)
  private class Bubble(var key: MessageKey, val original: CharSequence, val container: View) : View.OnLayoutChangeListener {
    var result: Result? = null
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
  private val recent = LruCache<MessageKey, Result>(64)
  private val failed = LruCache<MessageKey, Unit>(64)
  private var pendingTap: Pair<MessageKey, WeakReference<EmojiTextView>>? = null
  private var active: MessageKey? = null
  private var completion: CompletableDeferred<Unit>? = null

  val isAvailable: Boolean
    get() = BuildConfig.LOCAL_MESSAGE_TRANSLATION && Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "arm64-v8a"

  internal fun deviceLanguage(): TranslationLanguage? {
    val locale = ConfigurationCompat.getLocales(Resources.getSystem().configuration)[0] ?: return null
    return TranslationLanguages.device(locale)
  }

  private fun sourceLanguage(threadId: Long, target: TranslationLanguage): TranslationLanguage? {
    return TranslationLanguages.find(SignalStore.settings.translationLanguage(threadId)) ?: TranslationLanguages.defaultSource(target)
  }

  private val previewSettings = MutableLiveData(Unit)

  fun refreshLanguage(threadId: Long) {
    previewSettings.value = Unit
    val target = deviceLanguage() ?: return
    val from = sourceLanguage(threadId, target)
    if (pendingTap?.first?.threadId == threadId && pendingTap?.first?.from != from) pendingTap = null
    for (view in bubbles.keys.toList()) {
      val bubble = view.getTag(R.id.local_message_translation_binding) as? Bubble ?: continue
      if (bubble.key.threadId != threadId) continue
      val key = bubble.key.copy(from = from, target = target)
      if (key == bubble.key) continue
      bubble.restore()
      bubble.key = key
      if (key == active) bubble.highlight()
      view.setTextAsync(render(view, bubble, recent.get(key)))
    }
  }

  private fun render(view: EmojiTextView, bubble: Bubble, result: Result?): CharSequence {
    bubble.result = result
    return if (result == null || result.hidden) bubble.original else withTranslation(view, bubble.original, result.text)
  }

  private fun updateBubbles(key: MessageKey, result: Result?) {
    for (view in bubbles.keys.toList()) {
      val bubble = view.getTag(R.id.local_message_translation_binding) as? Bubble ?: continue
      if (bubble.key == key) {
        bubble.restore()
        view.setTextAsync(render(view, bubble, result))
      }
    }
  }

  internal fun notificationEnabled(threadId: Long): Boolean {
    if (!isAvailable || !SignalStore.settings.translateNotifications(threadId)) return false
    val from = TranslationLanguages.find(SignalStore.settings.translationLanguage(threadId)) ?: return false
    val target = deviceLanguage() ?: return false
    return from != target
  }

  private fun notificationKey(record: MessageRecord): MessageKey? {
    if (!isAvailable || !SignalStore.settings.translateNotifications(record.threadId) || !isEligible(record)) return null
    val from = TranslationLanguages.find(SignalStore.settings.translationLanguage(record.threadId)) ?: return null
    val target = deviceLanguage() ?: return null
    if (from == target || !from.matches(record.body)) return null
    return MessageKey(record.threadId, record.id, record.body.trim(), from, target)
  }

  // LruCache synchronizes reads. Only the main thread changes bubble visibility.
  internal fun notificationText(record: MessageRecord): String? {
    val key = notificationKey(record) ?: return null
    return recent.get(key)?.text?.let { "🟣 $it" }
  }

  internal suspend fun translateNotification(context: Context, record: MessageRecord): Boolean {
    val key = notificationKey(record) ?: return false
    return withContext(SignalDispatchers.Main) {
      while (active != null && recent.get(key) == null) completion?.await()
      if (notificationKey(record) != key || failed.get(key) != null) return@withContext false
      if (recent.get(key) == null) submit(context.applicationContext, key, manual = false).await()
      recent.get(key) != null
    }
  }

  @JvmStatic
  fun preview(context: Context, thread: ThreadWithRecipient, original: CharSequence): LiveData<CharSequence> {
    val id = thread.snippetMessageId
    if (!isAvailable || id <= 0 || thread.isOutgoing || thread.expiresIn != 0L || thread.body.isBlank()) return MutableLiveData(original)

    return previewSettings.switchMap { previewBody(context, thread, original) }
  }

  private fun previewBody(context: Context, thread: ThreadWithRecipient, original: CharSequence): LiveData<CharSequence> {
    val id = thread.snippetMessageId
    val threadId = thread.threadId
    // The row's existing LiveData observer cancels queued work when the row is recycled.
    return flow<CharSequence> {
      emit(original)
      val target = deviceLanguage() ?: return@flow
      val from = TranslationLanguages.find(SignalStore.settings.translationLanguage(threadId)) ?: return@flow
      if (from == target || !from.matches(thread.body) || !SignalStore.settings.autoTranslate(threadId)) return@flow
      val power = context.getSystemService(PowerManager::class.java)
      val plainKey = MessageKey(threadId, id, thread.body.trim(), from, target)
      val cached = recent.get(plainKey)
      if (cached != null) {
        emit("🟣 ${cached.text.replace('\n', ' ')}")
        return@flow
      }
      if (power?.isPowerSaveMode == true || failed.get(plainKey) != null) return@flow
      delay(350)
      val record = withContext(SignalDispatchers.IO) { SignalDatabase.messages.getMessageRecordOrNull(id) } ?: return@flow
      if (record.threadId != threadId || !isEligible(record) || !from.matches(record.body) || !thread.body.endsWith(record.body)) return@flow
      val key = plainKey.copy(source = record.body.trim())
      while (active != null && recent.get(key) == null) completion?.await()
      if (power?.isPowerSaveMode == true || failed.get(key) != null || !SignalStore.settings.autoTranslate(threadId) ||
        SignalStore.settings.translationLanguage(threadId) != from.tag || deviceLanguage() != target
      ) return@flow
      if (recent.get(key) == null) submit(context.applicationContext, key, manual = false).await()
      val result = recent.get(key) ?: return@flow
      val prefixLength = thread.body.length - record.body.length
      emit(SpannableStringBuilder(original, 0, prefixLength).append("🟣 ").append(result.text.replace('\n', ' ')))
    }.asLiveData(timeoutInMs = 0)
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
    val key = MessageKey(record.threadId, record.id, record.body.trim(), sourceLanguage(record.threadId, target), target)
    val bubble = Bubble(key, original, container)
    view.setTag(R.id.local_message_translation_binding, bubble)
    bubbles[view] = Unit
    if (key == active) bubble.highlight()
    return render(view, bubble, recent.get(key))
  }

  @JvmStatic
  fun translateTapped(view: EmojiTextView): Boolean {
    val bubble = view.getTag(R.id.local_message_translation_binding) as? Bubble ?: return false
    val cached = bubble.result ?: recent.get(bubble.key)
    if (cached != null) {
      cached.hidden = !cached.hidden
      recent.put(bubble.key, cached)
      updateBubbles(bubble.key, cached)
      return true
    }
    if (bubble.key.from == bubble.key.target) return false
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
    val from = sourceLanguage(threadId, target) ?: return
    if (from == target || !SignalStore.settings.autoTranslate(threadId)) return
    val candidates = withContext(SignalDispatchers.IO) {
      MessageTable.mmsReaderFor(SignalDatabase.messages.getConversation(threadId, limit = 5, filterCollapsed = true, incomingOnly = true)).use { reader ->
        generateSequence(reader::getNext)
          .filter { isEligible(it) && from.matches(it.body) }
          .map { MessageKey(it.threadId, it.id, it.body.trim(), from, target) }
          .toList()
      }
    }

    for (key in candidates) {
      while (active != null) completion?.await()
      if (!visible() || power?.isPowerSaveMode == true) return
      if (!SignalStore.settings.autoTranslate(threadId) || sourceLanguage(threadId, target) != from) return
      val cached = recent.get(key)
      if (cached == null && failed.get(key) == null) {
        submit(context, key, manual = false).await()
      } else if (cached?.hidden == true) {
        cached.hidden = false
        updateBubbles(key, cached)
      }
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
      val result = runTranslation(context, key)?.let { Result(it) }
      val needsModel = manual && result == null && !File(context.noBackupFilesDir, MODEL).isFile
      unload = worker.schedule({
        if (nativeLoaded) releaseNativeModel()
      }, 20, TimeUnit.SECONDS)
      main.post {
        active = null
        completion = null
        if (result == null) {
          failed.put(key, Unit)
          if (manual) {
            val message = if (needsModel) R.string.local_translation_missing_model else R.string.local_translation_failed
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
          }
        } else {
          failed.remove(key)
          recent.put(key, result)
        }
        updateBubbles(key, result)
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

  private fun runTranslation(context: Context, key: MessageKey): String? {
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

      val instruction = when {
        key.from?.tag in listOf("zh-Hans", "zh-Hant") && key.target.tag == "en" -> "将以下文本翻译成英语，只输出译文，不要额外解释："
        key.from == null -> "Translate the following text into ${key.target.name}. Output only the translation."
        else -> "Translate the following text from ${key.from.name} into ${key.target.name}. Output only the translation."
      }
      translateNative(model.absolutePath, key.source.toByteArray(Charsets.UTF_8), instruction)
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
  private external fun translateNative(path: String, input: ByteArray, instruction: String): ByteArray?
}
