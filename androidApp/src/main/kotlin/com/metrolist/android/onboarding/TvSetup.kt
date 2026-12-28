package com.metrolist.android.onboarding

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.metrolist.android.App
import com.metrolist.android.deviceconnect.AndroidDeviceConnect
import com.metrolist.android.ui.AndroidBridgeLinkHost
import com.metrolist.shared.deviceconnect.BridgeLinkButton
import com.metrolist.shared.deviceconnect.BridgeLinkCode
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.ui.onboarding.OnboardingPage
import com.metrolist.shared.ui.onboarding.OnboardingPageContent
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun TvSetup(
    page: OnboardingPageContent,
    preferences: @Composable (OnboardingPage) -> Unit,
    feature: @Composable () -> Unit,
) {
    val app = LocalContext.current.applicationContext as App
    val state by AndroidDeviceConnect.manager.state.collectAsState()
    LaunchedEffect(app) { app.restoreDeviceConnectIfEnabled() }
    val welcome = page.page == OnboardingPage.WELCOME
    if (welcome) AndroidBridgeLinkHost()
    key(page.page) {
        val next = remember { FocusRequester() }
        LaunchedEffect(page.isWorking) {
            if (!page.isWorking) {
                withFrameNanos { }
                next.requestFocus()
            }
        }
        Row(Modifier.fillMaxSize().padding(horizontal = 44.dp, vertical = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(36.dp)) {
            Surface(Modifier.weight(.95f).fillMaxHeight(), shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.secondaryContainer) {
                Column(Modifier.fillMaxSize().padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                    if (welcome && state.enabled && state.localDeviceId.isNotBlank()) {
                        BridgeLinkCode(state.localDeviceId)
                        Text(state.localDeviceName, maxLines = 1, style = MaterialTheme.typography.titleMedium)
                    } else {
                        Icon(page.icon, null, Modifier.size(56.dp))
                        Text(page.title, style = MaterialTheme.typography.headlineMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        Text("${page.step} / ${page.stepCount}", style = MaterialTheme.typography.titleMedium)
                        LinearProgressIndicator(progress = { page.step.toFloat() / page.stepCount })
                    }
                }
            }
            Column(Modifier.weight(1.25f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                    if (welcome) {
                        Text("Metrolist", style = MaterialTheme.typography.headlineLarge)
                        Text(stringResource(Res.string.bridge_pair_pair_help), style = MaterialTheme.typography.titleLarge)
                        if (state.enabled) BridgeLinkButton()
                    } else {
                        Text(page.description, style = MaterialTheme.typography.titleLarge)
                        if (page.page == OnboardingPage.LANGUAGE_LYRICS || page.page == OnboardingPage.PLAYBACK)
                            preferences(page.page)
                        feature()
                    }
                    page.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (page.isWorking) LinearProgressIndicator()
                }
                Button(page.onPrimary, Modifier.fillMaxWidth().heightIn(min = 48.dp).focusRequester(next),
                    enabled = !page.isWorking) {
                    Text(if (welcome) stringResource(Res.string.skip) else page.primaryLabel)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    page.onBack?.let { TextButton(onClick = it, enabled = !page.isWorking) { Text(page.backLabel) } }
                    page.onSecondary?.let { OutlinedButton(onClick = it, enabled = !page.isWorking) {
                        Text(page.secondaryLabel.orEmpty())
                    } }
                }
            }
        }
    }
}
