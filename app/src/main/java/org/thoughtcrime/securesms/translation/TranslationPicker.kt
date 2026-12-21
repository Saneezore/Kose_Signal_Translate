/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.translation

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.CheckedTextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.core.os.ConfigurationCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.signal.core.util.dp
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.keyvalue.SignalStore
import java.text.Collator
import java.util.Locale

internal fun showTranslationPicker(context: Context, threadId: Long, onChanged: () -> Unit): AlertDialog {
  val settings = SignalStore.settings
  val selected = TranslationLanguages.find(settings.translationLanguage(threadId))
  val ui = ConfigurationCompat.getLocales(context.resources.configuration)[0] ?: Locale.getDefault()
  val languages = TranslationLanguages.all
  val limit = TranslationLanguages.SHORTLIST_SIZE
  val choices = languages.take(limit).toMutableList()
  val rows = object : ArrayAdapter<String>(context, android.R.layout.simple_list_item_single_choice) {
    override fun getViewTypeCount() = 2

    override fun getItemViewType(position: Int) = if (position == choices.size) 1 else 0

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
      val row = super.getView(position, convertView, parent) as CheckedTextView
      if (position == choices.size) row.checkMarkDrawable = null
      row.setSingleLine(false)
      row.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
      row.minimumHeight = 48.dp
      return row
    }
  }
  rows.addAll(choices.map { it.label(ui) })
  rows.add(context.getString(R.string.local_translation_more))

  val auto = SwitchCompat(context).apply {
    setText(R.string.local_translation_auto)
    setPadding(24.dp, 16.dp, 24.dp, 8.dp)
    isChecked = settings.autoTranslate(threadId)
    setOnCheckedChangeListener { _, enabled ->
      settings.setAutoTranslate(threadId, enabled)
      onChanged()
    }
  }

  val switches = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    addView(auto)
    addView(SwitchCompat(context).apply {
      setText(R.string.local_translation_notifications)
      setPadding(24.dp, 8.dp, 24.dp, 16.dp)
      isChecked = settings.translateNotifications(threadId)
      setOnCheckedChangeListener { _, enabled ->
        settings.setTranslateNotifications(threadId, enabled)
      }
    })
  }

  val builder = MaterialAlertDialogBuilder(context)
    .setTitle(R.string.local_translation_select)
    .setView(switches)
    .setSingleChoiceItems(rows, choices.indexOfFirst { it == selected }) { dialog, position ->
      if (position == choices.size) {
        val collator = Collator.getInstance(ui)
        val more = languages.drop(limit).map { it to it.label(ui) }
          .sortedWith { a, b -> collator.compare(a.second.substringAfter(" — "), b.second.substringAfter(" — ")) }
        choices.addAll(more.map { it.first })
        rows.setNotifyOnChange(false)
        rows.remove(context.getString(R.string.local_translation_more))
        rows.addAll(more.map { it.second })
        rows.notifyDataSetChanged()
        val list = (dialog as AlertDialog).listView
        list.clearChoices()
        val checked = choices.indexOfFirst { it == selected }
        if (checked >= 0) list.setItemChecked(checked, true)
        list.setSelection(if (checked >= limit) checked else limit)
      } else {
        settings.setTranslationLanguage(threadId, choices[position].tag)
        onChanged()
        dialog.dismiss()
      }
    }
    .setPositiveButton(android.R.string.ok, null)
  if (selected != null) {
    builder.setNeutralButton(R.string.ChatWallpaperFragment__reset) { _, _ ->
      settings.setTranslationLanguage(threadId, null)
      onChanged()
    }
  }
  return builder.show()
}
