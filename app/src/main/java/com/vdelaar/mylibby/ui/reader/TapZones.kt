package com.vdelaar.mylibby.ui.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.vdelaar.mylibby.R
import com.vdelaar.mylibby.core.datastore.DefaultTapZones
import com.vdelaar.mylibby.core.datastore.ReaderSettings
import com.vdelaar.mylibby.core.datastore.TapAction
import com.vdelaar.mylibby.core.datastore.zoneAction

/**
 * The nine tap zones of a page, drawn as a page: tap a zone to choose what a tap there does. The middle zone is always the
 * menu (so the way out of the book and into the settings is never lost). Both reading engines follow this layout.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TapZonesSheet(settings: ReaderSettings, update: ((ReaderSettings) -> ReaderSettings) -> Unit, onDismiss: () -> Unit) {
    var menuFor by remember { mutableIntStateOf(-1) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.tap_zones), style = MaterialTheme.typography.titleLarge, modifier = Modifier.fillMaxWidth())
            Text(
                stringResource(R.string.tap_zones_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 16.dp),
            )
            // The page: 3 × 3 zones.
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.widthIn(max = 300.dp).fillMaxWidth().aspectRatio(0.85f),
            ) {
                Column(Modifier.fillMaxSize().padding(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (row in 0..2) {
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (col in 0..2) {
                                val index = row * 3 + col
                                val action = settings.zoneAction(index)
                                val locked = index == 4
                                Box(Modifier.weight(1f).fillMaxSize()) {
                                    Surface(
                                        onClick = { if (!locked) menuFor = index },
                                        enabled = !locked,
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (locked) MaterialTheme.colorScheme.primaryContainer
                                        else if (action == TapAction.NONE) MaterialTheme.colorScheme.surface
                                        else MaterialTheme.colorScheme.secondaryContainer,
                                        modifier = Modifier.fillMaxSize(),
                                    ) {
                                        Column(Modifier.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                            if (locked) Icon(Icons.Rounded.Lock, null, Modifier.padding(bottom = 2.dp))
                                            Text(
                                                stringResource(action.label),
                                                style = MaterialTheme.typography.labelMedium,
                                                textAlign = TextAlign.Center,
                                                maxLines = 2,
                                            )
                                        }
                                    }
                                    DropdownMenu(expanded = menuFor == index, onDismissRequest = { menuFor = -1 }) {
                                        // The menu can sit in more than one zone; the middle one is the one that can never be taken away.
                                        TapAction.entries.forEach { a ->
                                            DropdownMenuItem(
                                                text = { Text(stringResource(a.label)) },
                                                onClick = {
                                                    menuFor = -1
                                                    update { s -> s.copy(tapZones = List(9) { i -> if (i == index) a else s.zoneAction(i) }) }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Text(
                stringResource(R.string.tap_zones_locked),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
            TextButton(onClick = { update { it.copy(tapZones = DefaultTapZones) } }, modifier = Modifier.padding(top = 4.dp)) {
                Text(stringResource(R.string.tap_zones_reset))
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
