package com.lyricautopsy.app.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * The single-choice layout list shared by the practice heading and
 * 精听设置. Each row carries a short description and the current choice is
 * marked with a check. Dismissing only closes the menu; it never writes a
 * preference.
 */
@Composable
internal fun PracticeLayoutSelector(
    current: PracticeLayout,
    onSelect: (PracticeLayout) -> Unit,
    tagPrefix: String,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(
            onClick = { expanded = true },
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                horizontal = 4.dp,
                vertical = 0.dp,
            ),
            modifier = Modifier
                .heightIn(min = 28.dp)
                .testTag("${tagPrefix}_selector"),
        ) {
            Text(
                text = "${current.label}  ▾",
                style = MaterialTheme.typography.labelMedium,
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            PracticeLayout.entries.forEach { option ->
                val isCurrent = option == current
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                if (isCurrent) "✓ ${option.label}" else option.label,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("${tagPrefix}_check_${option.storageKey}"),
                            )
                            Text(
                                option.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    onClick = {
                        expanded = false
                        // Re-selecting the current row is a no-op, so dismissing
                        // or confirming the current choice cannot restart audio.
                        if (!isCurrent) onSelect(option)
                    },
                    modifier = Modifier
                        .testTag("${tagPrefix}_option_${option.storageKey}")
                        .semantics {
                            role = Role.Button
                            selected = isCurrent
                            contentDescription = "${option.label}，${option.description}" +
                                if (isCurrent) "，已选中" else ""
                        },
                )
            }
        }
    }
}
