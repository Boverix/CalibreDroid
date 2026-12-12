package net.calibredroid.ui.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** What the virtual library dialog edits: a new one (no [previousName]) or an existing one. */
data class VirtualLibraryDraft(val name: String, val search: String, val previousName: String?)

/**
 * calibre's virtual libraries: a chip showing the current one, with a menu to switch,
 * and (for the phone library) to create or edit one.
 */
@Composable
fun VirtualLibraryChip(
    state: LibraryUiState,
    onAction: (LibraryAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (state.virtualLibraries.isEmpty() && !state.canEditVirtualLibraries) return
    var open by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf<VirtualLibraryDraft?>(null) }
    Box(modifier) {
        AssistChip(
            onClick = { open = true },
            label = { Text(state.virtualLibrary ?: "All books", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Icons.Default.CollectionsBookmark, contentDescription = "Virtual library") },
            trailingIcon = { Icon(Icons.Default.ArrowDropDown, contentDescription = null) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("All books") },
                trailingIcon = { if (state.virtualLibrary == null) Icon(Icons.Default.Check, contentDescription = "Selected") },
                onClick = { open = false; onAction(LibraryAction.SelectVirtualLibrary(null)) },
            )
            state.virtualLibraries.keys.forEach { name ->
                DropdownMenuItem(
                    text = { Text(name) },
                    trailingIcon = { if (name == state.virtualLibrary) Icon(Icons.Default.Check, contentDescription = "Selected") },
                    onClick = { open = false; onAction(LibraryAction.SelectVirtualLibrary(name)) },
                )
            }
            if (state.canEditVirtualLibraries) {
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(if (state.query.isBlank()) "New virtual library…" else "Save this search as a virtual library…") },
                    leadingIcon = { Icon(Icons.Default.Add, contentDescription = null) },
                    onClick = { open = false; draft = VirtualLibraryDraft("", state.query, null) },
                )
                state.virtualLibrary?.let { current ->
                    DropdownMenuItem(
                        text = { Text("Edit \"$current\"…") },
                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                        onClick = {
                            open = false
                            draft = VirtualLibraryDraft(current, state.virtualLibraries[current].orEmpty(), current)
                        },
                    )
                }
            }
        }
    }
    draft?.let { d ->
        VirtualLibraryDialog(
            draft = d,
            onDismiss = { draft = null },
            onSave = { name, search -> draft = null; onAction(LibraryAction.SaveVirtualLibrary(name, search, d.previousName)) },
            onDelete = d.previousName?.let { old -> { draft = null; onAction(LibraryAction.DeleteVirtualLibrary(old)) } },
        )
    }
}

@Composable
fun VirtualLibraryDialog(
    draft: VirtualLibraryDraft,
    onDismiss: () -> Unit,
    onSave: (name: String, search: String) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var name by rememberSaveable { mutableStateOf(draft.name) }
    var search by rememberSaveable { mutableStateOf(draft.search) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (draft.previousName == null) "New virtual library" else "Edit virtual library") },
        text = {
            Column {
                Text(
                    "Shows only the books matching a search, in this app, on the web page and in OPDS.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                OutlinedTextField(
                    value = search, onValueChange = { search = it }, label = { Text("Search") },
                    placeholder = { Text("e.g. tags:\"science fiction\" and not tags:read") },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && search.isNotBlank(), onClick = { onSave(name, search) }) { Text("Save") }
        },
        dismissButton = {
            if (onDelete != null) TextButton(onClick = onDelete) { Text("Delete") }
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
