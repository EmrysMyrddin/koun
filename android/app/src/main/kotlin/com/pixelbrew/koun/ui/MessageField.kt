package com.pixelbrew.koun.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.pixelbrew.koun.model.PlanStore
import kotlinx.coroutines.launch

/**
 * The field to write to the reviewer about a capture: an answer to its question, a correction, a request. It
 * reads it right away. The keyboard's microphone dictates.
 */
@Composable
fun MessageField(
    capture: String,
    modifier: Modifier = Modifier,
    placeholder: String = "Votre réponse…",
    action: String = "Répondre",
) {
    val scope = rememberCoroutineScope()
    var text by rememberSaveable(capture) { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    val message = text.trim()

    Row(modifier, verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            placeholder = { Text(placeholder) },
            minLines = 1,
            maxLines = 5,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.weight(1f),
        )
        Button(
            onClick = {
                sending = true
                scope.launch {
                    if (PlanStore.send(message, capture)) text = ""
                    sending = false
                }
            },
            enabled = message.isNotEmpty() && !sending,
            modifier = Modifier.padding(bottom = 4.dp),
        ) {
            if (sending) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(action)
        }
    }
}
