package com.radami.migrainewatch.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Something the user asked for that the system is stopping, with the one action that fixes it.
 * Settings shows one under each feature it affects, so nothing fails without a word.
 *
 * @param message what isn't working and what it means for the user.
 * @param actionLabel the button's text: "Allow", "Open settings".
 * @param actionDescription the button's full action for screen readers and tests.
 */
@Composable
fun ProblemCard(
    message: String,
    actionLabel: String,
    actionDescription: String,
    onAction: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = onAction,
                modifier = Modifier.semantics { contentDescription = actionDescription }
            ) {
                Text(actionLabel)
            }
        }
    }
}
