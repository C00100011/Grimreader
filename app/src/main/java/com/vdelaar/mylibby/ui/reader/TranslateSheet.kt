package com.vdelaar.mylibby.ui.reader

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.vdelaar.mylibby.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class Loaded(val apps: TextApps, val icons: Map<String, ImageBitmap>)

private fun load(context: Context): Loaded {
    val apps = findTextApps(context)
    val icons = (apps.main + apps.other).mapNotNull { app ->
        // An app uninstalled a moment ago has no icon any more.
        runCatching { app.packageName to context.packageManager.getApplicationIcon(app.packageName).toBitmap(96, 96).asImageBitmap() }.getOrNull()
    }.toMap()
    return Loaded(apps, icons)
}

/** Asks which installed translator or dictionary gets the selected [text]; apps that merely take text are behind "Other apps…". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranslateSheet(text: String, onPick: (TextApp) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val loaded by produceState<Loaded?>(null) { value = withContext(Dispatchers.IO) { load(context) } }
    var showOther by remember { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = 640.dp,
    ) {
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 8.dp)) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp)) {
                Text(stringResource(R.string.sel_translate), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            val l = loaded
            if (l == null) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                if (l.apps.main.isEmpty()) Text(
                    stringResource(R.string.translate_none),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                )
                l.apps.main.forEach { AppRow(it, l.icons[it.packageName], onPick) }
                if (l.apps.other.isNotEmpty()) {
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    if (showOther) l.apps.other.forEach { AppRow(it, l.icons[it.packageName], onPick) }
                    else Text(
                        stringResource(R.string.translate_other),
                        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { showOther = true }.padding(horizontal = 20.dp, vertical = 16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AppRow(app: TextApp, icon: ImageBitmap?, onPick: (TextApp) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button) { onPick(app) }.padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp)) { icon?.let { Image(it, null, Modifier.size(36.dp)) } }
        Text(app.label, style = MaterialTheme.typography.bodyLarge)
    }
}
