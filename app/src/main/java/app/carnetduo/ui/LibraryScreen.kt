package app.carnetduo.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.carnetduo.Accent
import app.carnetduo.InkBlue
import app.carnetduo.Sand
import app.carnetduo.data.NotebookMeta
import app.carnetduo.data.Paper
import app.carnetduo.data.Store
import java.text.DateFormat
import java.util.Date

fun subjectColor(name: String): Color {
    var h = 0
    for (c in name.ifEmpty { "?" }) h = (h * 31 + c.code) % 360
    return Color.hsl(h.toFloat(), 0.45f, 0.42f)
}

@Composable
fun LibraryScreen(store: Store, incomingPdf: Uri?, onIncomingHandled: () -> Unit, onOpen: (String) -> Unit) {
    var version by remember { mutableIntStateOf(0) }
    val all = remember(version) { store.list() }
    var filter by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var showNew by remember { mutableStateOf(false) }
    var newPdf by remember { mutableStateOf<Uri?>(null) }
    var toDelete by remember { mutableStateOf<NotebookMeta?>(null) }

    LaunchedEffect(incomingPdf) {
        if (incomingPdf != null) { newPdf = incomingPdf; showNew = true; onIncomingHandled() }
    }

    val subjects = all.map { it.subject.ifBlank { "Sans matière" } }.distinct().sorted()
    val list = all.filter {
        (filter == null || it.subject.ifBlank { "Sans matière" } == filter) &&
            (query.isBlank() || it.title.contains(query, true) || it.subject.contains(query, true))
    }

    Column(Modifier.fillMaxSize().background(if (app.carnetduo.Prefs.eInk) Color.White else Sand)) {
        Row(
            Modifier.fillMaxWidth().background(InkBlue).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("◧ Carnet Duo", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                placeholder = { Text("Rechercher un cahier…") },
                modifier = Modifier.weight(1f).background(Color.White, RoundedCornerShape(8.dp)),
            )
            Button(onClick = { newPdf = null; showNew = true }, colors = ButtonDefaults.buttonColors(containerColor = Accent)) {
                Text("+ Nouveau cahier")
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = filter == null, onClick = { filter = null }, label = { Text("Toutes") })
            subjects.forEach { s -> FilterChip(selected = filter == s, onClick = { filter = s }, label = { Text(s) }) }
        }
        if (all.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(40.dp), contentAlignment = Alignment.TopCenter) {
                Text("Aucun cahier pour l'instant. Crée le premier avec « + Nouveau cahier », en y joignant éventuellement le PDF du cours.", color = Color(0xFF6F7685))
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(200.dp),
            contentPadding = PaddingValues(20.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(list, key = { it.id }) { nb -> NotebookCard(nb, onClick = { onOpen(nb.id) }, onDelete = { toDelete = nb }) }
        }
    }

    if (showNew) NewNotebookDialog(
        initialPdf = newPdf,
        subjects = subjects,
        onDismiss = { showNew = false },
        onCreate = { title, subject, paper, pdf ->
            showNew = false
            val meta = store.create(title, subject, paper, pdf)
            version++
            onOpen(meta.id)
        },
    )

    toDelete?.let { nb ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Supprimer « ${nb.title} » ?") },
            text = { Text("Le cahier, ses notes et son PDF seront effacés de la tablette.") },
            confirmButton = { TextButton(onClick = { store.delete(nb.id); toDelete = null; version++ }) { Text("Supprimer", color = Color(0xFFB9382F)) } },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Annuler") } },
        )
    }
}

@Composable
private fun NotebookCard(nb: NotebookMeta, onClick: () -> Unit, onDelete: () -> Unit) {
    val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(nb.updated))
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick), shape = RoundedCornerShape(12.dp)) {
        Box(Modifier.fillMaxWidth().height(100.dp).background(subjectColor(nb.subject)).padding(12.dp)) {
            Text(nb.subject.ifBlank { "Sans matière" }, color = Color.White, fontWeight = FontWeight.SemiBold, modifier = Modifier.align(Alignment.BottomStart))
            Text("✕", color = Color.White, modifier = Modifier.align(Alignment.TopEnd).clickable(onClick = onDelete).padding(4.dp))
        }
        Column(Modifier.padding(12.dp)) {
            Text(nb.title, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text((if (nb.hasPdf) "PDF + " else "") + "${nb.pageCount} page(s) de notes", fontSize = 13.sp, color = Color(0xFF6F7685))
            Text("Modifié le $date", fontSize = 13.sp, color = Color(0xFF6F7685))
        }
    }
}

@Composable
private fun NewNotebookDialog(
    initialPdf: Uri?,
    subjects: List<String>,
    onDismiss: () -> Unit,
    onCreate: (String, String, Paper, Uri?) -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var subject by remember { mutableStateOf("") }
    var paper by remember { mutableStateOf(Paper.GRID) }
    var pdf by remember { mutableStateOf(initialPdf) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) pdf = it }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Nouveau cahier") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("Titre") }, placeholder = { Text("ex. Chapitre 3 – Suites") }, singleLine = true)
                OutlinedTextField(subject, { subject = it }, label = { Text("Matière") }, placeholder = { Text("ex. Maths") }, singleLine = true)
                if (subjects.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    subjects.filter { it != "Sans matière" }.forEach { s -> FilterChip(selected = subject == s, onClick = { subject = s }, label = { Text(s) }) }
                }
                Text("Papier", fontSize = 13.sp, color = Color(0xFF6F7685))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Paper.entries.forEach { p -> FilterChip(selected = paper == p, onClick = { paper = p }, label = { Text(p.label) }) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { pick.launch(arrayOf("application/pdf")) }) { Text(if (pdf == null) "Joindre le PDF du cours" else "Changer de PDF") }
                    Spacer(Modifier.width(10.dp))
                    Text(if (pdf == null) "facultatif" else "PDF choisi ✓", fontSize = 13.sp, color = Color(0xFF6F7685))
                }
            }
        },
        confirmButton = {
            Button(onClick = { onCreate(title.trim().ifEmpty { "Sans titre" }, subject.trim(), paper, pdf) }) { Text("Créer") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
    )
}
