package io.theficos.ereader.ui.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.theficos.ereader.ui.components.MarbledInk
import io.theficos.ereader.ui.theme.QuireTheme
import io.theficos.ereader.ui.localizedDescription
import io.theficos.quire.R

/** Both local reading and server setup work on the first launch. */
@Composable
fun WelcomeScreen(
    onConnectServer: () -> Unit,
    onCloudSignIn: () -> Unit,
    onSkipOffline: () -> Unit,
) {
    Surface(modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(24.dp)) {
            val artworkHeight = (maxHeight - 420.dp * LocalDensity.current.fontScale).coerceIn(0.dp, 180.dp)
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (artworkHeight >= 72.dp) {
                    MarbledInk(Modifier.fillMaxWidth().height(artworkHeight))
                    Spacer(modifier = Modifier.height(24.dp))
                }
                Text(
                    text = stringResource(R.string.common_welcome_to_quire),
                    style = MaterialTheme.typography.displaySmall,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.onboarding_how_would_you_like_to_read),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(40.dp))

                Button(
                    onClick = onConnectServer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .localizedDescription(R.string.common_connect_to_my_server),
                ) {
                    Text(stringResource(R.string.common_connect_to_my_server))
                }
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedButton(
                    onClick = onSkipOffline,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.common_skip_use_offline_only)) }
                Spacer(modifier = Modifier.height(16.dp))
                TextButton(onClick = onCloudSignIn) {
                    Text(stringResource(R.string.onboarding_quinio_cloud_is_coming_soon))
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun WelcomeScreenPreview() {
    QuireTheme {
        WelcomeScreen(
            onConnectServer = {},
            onCloudSignIn = {},
            onSkipOffline = {},
        )
    }
}
