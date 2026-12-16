package com.vdelaar.mylibby.ui.settings

import android.net.Uri
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vdelaar.mylibby.R
import com.vdelaar.mylibby.core.network.CertProblem
import com.vdelaar.mylibby.core.network.ClientCertInfo
import com.vdelaar.mylibby.core.network.GatewayAuth
import com.vdelaar.mylibby.core.network.GatewayHeader
import com.vdelaar.mylibby.core.network.GatewayRules
import com.vdelaar.mylibby.core.network.GatewayState
import com.vdelaar.mylibby.core.network.HeaderProblem
import com.vdelaar.mylibby.ui.appContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

/** One line for a settings row: "2 headers · certificate", or that nothing is set. */
@Composable
fun gatewaySummary(state: GatewayState): String {
    if (!state.configured) return stringResource(R.string.gw_row_none)
    val parts = buildList {
        if (state.headers.isNotEmpty()) add(pluralStringResource(R.plurals.gw_row_headers, state.headers.size, state.headers.size))
        if (state.certificate != null) add(stringResource(R.string.gw_row_cert))
    }
    return parts.joinToString(" · ")
}

/** Settings: the same form in a sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GatewaySheet(onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
            Text(stringResource(R.string.gw_title), style = MaterialTheme.typography.titleLarge)
            GatewayForm()
        }
    }
}

private val RowsSaver = listSaver<SnapshotStateList<GatewayHeader>, String>(
    save = { rows -> rows.flatMap { listOf(it.name, it.value) } },
    restore = { flat -> flat.chunked(2).map { GatewayHeader(it[0], it[1]) }.toMutableStateList() },
)

/**
 * Optional settings for a server behind a proxy or tunnel (Cloudflare Tunnel / Access, Pangolin, mTLS): extra request
 * headers and a client certificate. Changes apply at once, so they are in place for the sign-in that follows.
 */
@Composable
fun GatewayForm(modifier: Modifier = Modifier) {
    val c = appContainer()
    val gateway = c.gateway
    val state by gateway.state.collectAsStateWithLifecycle()
    val rows = rememberSaveable(saver = RowsSaver) { state.headers.toMutableStateList() }
    fun commit() { gateway.setHeaders(rows.toList()) }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.gw_intro), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

        Text(stringResource(R.string.gw_headers), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.gw_headers_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        rows.forEachIndexed { i, row ->
            HeaderRow(
                row = row,
                problem = GatewayRules.validate(row, rows.take(i).filter { it.name.isNotBlank() }).takeIf { row.name.isNotBlank() || row.value.isNotBlank() },
                onChange = { rows[i] = it; commit() },
                onRemove = { rows.removeAt(i); commit() },
            )
        }
        if (rows.any { it.name.isNotBlank() && it.value.isBlank() }) {
            Text(stringResource(R.string.gw_incomplete), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            AssistChip(onClick = { rows += GatewayHeader("", "") }, label = { Text(stringResource(R.string.gw_add_header)) }, leadingIcon = { Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)) })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            GatewayRules.presets.forEach { (label, names) ->
                AssistChip(
                    onClick = {
                        names.forEach { n -> if (rows.none { it.name.equals(n, ignoreCase = true) }) rows += GatewayHeader(n, "") }
                    },
                    label = { Text(label) },
                )
            }
        }

        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        CertificateSection(gateway, state.certificate) { c.api.resetConnections() }
    }
}

@Composable
private fun HeaderRow(row: GatewayHeader, problem: HeaderProblem?, onChange: (GatewayHeader) -> Unit, onRemove: () -> Unit) {
    var show by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedTextField(
                value = row.name,
                onValueChange = { onChange(row.copy(name = it)) },
                label = { Text(stringResource(R.string.gw_header_name)) },
                placeholder = { Text("CF-Access-Client-Id") },
                singleLine = true,
                isError = problem != null && problem != HeaderProblem.INVALID_VALUE,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onRemove) { Icon(Icons.Rounded.Close, stringResource(R.string.gw_remove_header)) }
        }
        OutlinedTextField(
            value = row.value,
            onValueChange = { onChange(row.copy(value = it)) },
            label = { Text(stringResource(R.string.gw_header_value)) },
            singleLine = true,
            isError = problem == HeaderProblem.INVALID_VALUE,
            visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                IconButton(onClick = { show = !show }) {
                    Icon(if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, stringResource(if (show) R.string.gw_hide_value else R.string.gw_show_value))
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        problem?.let {
            Text(
                stringResource(
                    when (it) {
                        HeaderProblem.EMPTY_NAME -> R.string.gw_problem_empty
                        HeaderProblem.INVALID_NAME -> R.string.gw_problem_name
                        HeaderProblem.RESERVED -> R.string.gw_problem_reserved
                        HeaderProblem.INVALID_VALUE -> R.string.gw_problem_value
                        HeaderProblem.DUPLICATE -> R.string.gw_problem_duplicate
                    },
                ),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun CertificateSection(gateway: GatewayAuth, cert: ClientCertInfo?, onChanged: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var picked by remember { mutableStateOf<ByteArray?>(null) }
    var password by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<CertProblem?>(null) }
    var showPassword by rememberSaveable { mutableStateOf(false) }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { it.readNBytes(GatewayRules.MAX_CERT_BYTES + 1) }
                }.getOrNull()
            }
            when {
                bytes == null || bytes.isEmpty() -> error = CertProblem.NOT_A_CERTIFICATE
                bytes.size > GatewayRules.MAX_CERT_BYTES -> error = CertProblem.TOO_LARGE
                else -> { error = null; password = ""; picked = bytes }
            }
        }
    }

    Text(stringResource(R.string.gw_cert), style = MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.gw_cert_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

    if (cert != null) {
        val date = DateFormat.getMediumDateFormat(context).format(Date(cert.validUntil))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(cert.subject, style = MaterialTheme.typography.bodyMedium)
            Text(
                stringResource(if (cert.expired) R.string.gw_cert_expired else R.string.gw_cert_valid_until, date),
                style = MaterialTheme.typography.bodySmall,
                color = if (cert.expired) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { pick.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.gw_cert_replace)) }
            TextButton(onClick = { gateway.removeCertificate(); onChanged() }) { Text(stringResource(R.string.gw_cert_remove)) }
        }
    } else {
        OutlinedButton(onClick = { pick.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.gw_cert_choose)) }
    }
    error?.takeUnless { picked != null && it == CertProblem.WRONG_PASSWORD }?.let {
        Text(
            stringResource(
                when (it) {
                    CertProblem.WRONG_PASSWORD -> R.string.gw_cert_err_password
                    CertProblem.NOT_A_CERTIFICATE -> R.string.gw_cert_err_file
                    CertProblem.NO_KEY -> R.string.gw_cert_err_nokey
                    CertProblem.TOO_LARGE -> R.string.gw_cert_err_large
                },
            ),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
        )
    }

    val bytes = picked
    if (bytes != null) {
        AlertDialog(
            onDismissRequest = { picked = null },
            title = { Text(stringResource(R.string.gw_cert_password_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.gw_cert_password_body))
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.password)) },
                        isError = error == CertProblem.WRONG_PASSWORD,
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = {
                            IconButton(onClick = { showPassword = !showPassword }) {
                                Icon(if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, stringResource(R.string.show_password))
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (error == CertProblem.WRONG_PASSWORD) {
                        Text(stringResource(R.string.gw_cert_err_password), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        val result = withContext(Dispatchers.Default) { gateway.importCertificate(bytes, password.toCharArray()) }
                        result
                            .onSuccess { error = null; picked = null; password = ""; onChanged() }
                            .onFailure { e ->
                                val problem = (e as? GatewayAuth.CertException)?.problem ?: CertProblem.NOT_A_CERTIFICATE
                                error = problem
                                // A wrong password can be retried in the same dialog; anything else is about the file.
                                if (problem != CertProblem.WRONG_PASSWORD) picked = null
                            }
                    }
                }) { Text(stringResource(R.string.gw_cert_import)) }
            },
            dismissButton = { TextButton(onClick = { picked = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}
