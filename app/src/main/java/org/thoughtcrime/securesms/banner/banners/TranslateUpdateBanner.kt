package org.thoughtcrime.securesms.banner.banners

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import org.signal.core.ui.compose.SignalIcons
import org.signal.core.util.concurrent.SignalExecutors
import org.thoughtcrime.securesms.BuildConfig
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.banner.Banner
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.translation.newerTranslateRelease
import org.thoughtcrime.securesms.util.CommunicationActions
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

object TranslateUpdateBanner : Banner<String>() {
  private const val RELEASES = "https://github.com/Saneezore/Kose_Signal_Translate/releases"
  private val available = MutableStateFlow<String?>(null)

  override val enabled get() = available.value != null
  override val dataFlow = available.filterNotNull()
  override val stateUpdates = available.map { Unit }.onStart {
    if (BuildConfig.LOCAL_MESSAGE_TRANSLATION) checkForUpdate()
  }

  @Synchronized
  private fun checkForUpdate() {
    val store = SignalStore.misc
    val installed = BuildConfig.SIGNAL_TRANSLATE_VERSION
    available.value = newerTranslateRelease(store.translateLatestRelease, installed, store.translateDismissedRelease)
    val now = System.currentTimeMillis()
    if (now - store.translateLastUpdateCheck in 0L until TimeUnit.DAYS.toMillis(1)) return
    store.translateLastUpdateCheck = now

    SignalExecutors.BOUNDED_IO.execute {
      val tag = try {
        fetchLatestTag() ?: return@execute
      } catch (_: IOException) {
        return@execute
      }
      synchronized(this) {
        store.translateLatestRelease = tag
        available.value = newerTranslateRelease(tag, installed, store.translateDismissedRelease)
      }
    }
  }

  private fun fetchLatestTag(): String? {
    val connection = URL("$RELEASES/latest").openConnection() as HttpURLConnection
    try {
      connection.connectTimeout = 10000
      connection.readTimeout = 10000
      connection.setRequestProperty("User-Agent", "Signal-Translate")
      // GitHub redirects to the stable tag. Avoid downloading the page or using the rate-limited API.
      connection.requestMethod = "HEAD"
      connection.instanceFollowRedirects = false
      if (connection.responseCode !in 300..399) return null
      return connection.getHeaderField("Location")?.substringAfter("/releases/tag/", "")?.takeIf { it.isNotEmpty() }
    } finally {
      connection.disconnect()
    }
  }

  @Synchronized
  private fun dismiss(tag: String) {
    SignalStore.misc.translateDismissedRelease = tag
    if (available.value == tag) available.value = null
  }

  private fun openReleases(context: Context) {
    // Keep verified GitHub app links from taking over the browser action.
    val intent = Intent(Intent.ACTION_VIEW, RELEASES.toUri()).apply {
      selector = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER)
    }
    try {
      context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
      CommunicationActions.openBrowserLink(context, RELEASES)
    }
  }

  @Composable
  override fun DisplayBanner(model: String, contentPadding: PaddingValues) {
    val context = LocalContext.current
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .background(MaterialTheme.colorScheme.secondaryContainer)
        .clickable { openReleases(context) },
      verticalAlignment = Alignment.CenterVertically
    ) {
      Text(
        text = stringResource(R.string.TranslateUpdateBanner__available),
        color = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.weight(1f).padding(contentPadding)
      )
      IconButton(onClick = { dismiss(model) }) {
        Icon(
          painter = SignalIcons.X.painter,
          contentDescription = stringResource(R.string.SetUpUsernameBanner__dismiss),
          tint = MaterialTheme.colorScheme.onSecondaryContainer
        )
      }
    }
  }
}
