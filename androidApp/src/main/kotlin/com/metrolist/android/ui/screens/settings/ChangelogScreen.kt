@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.metrolist.android.ui.screens.settings

import android.content.Context
import com.metrolist.android.BuildConfig
import com.metrolist.shared.generated.resources.bridge_notes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.metrolist.android.ui.component.AdaptiveModalBottomSheet
import com.metrolist.android.update.GitHubRelease
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.close
import com.metrolist.shared.generated.resources.updates_release_notes_title
import com.metrolist.shared.ui.update.GitHubMarkdown
import com.metrolist.shared.ui.update.rememberReleaseNotesState
import com.mikepenz.markdown.model.State
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReleaseNotesSheet(
    release: GitHubRelease,
    onDismiss: () -> Unit,
) {
    val markdownState = rememberReleaseNotesState(release.body.orEmpty())
    if (markdownState is State.Loading) return

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Text(
                    stringResource(Res.string.updates_release_notes_title, release.version),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
            item { Text("Bridge 14.1.0 · 15", style = MaterialTheme.typography.titleMedium) }
            item { Text(stringResource(Res.string.bridge_notes)) }
            item { GitHubMarkdown(markdownState) }
            item {
                TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(Res.string.close))
                }
            }
        }
    }
}

internal fun bridgeRelease(context: Context): GitHubRelease {
    val language = context.resources.configuration.locales[0].language
    val file = if (language == "ru") "changes-ru.md" else "changes.md"
    return GitHubRelease(
        tagName = BuildConfig.VERSION_NAME,
        body = context.assets.open("musicbridge/$file").bufferedReader().use { it.readText() },
        htmlUrl = "https://github.com/MetrolistGroup/Metrolist/releases/tag/v14.1.0",
    )
}
