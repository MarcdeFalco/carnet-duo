package app.carnetduo.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.Checkbox
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import app.carnetduo.view.GraphKind
import app.carnetduo.view.Clipboard
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.carnetduo.Accent
import app.carnetduo.InkBlue
import app.carnetduo.data.Layout
import app.carnetduo.data.Paper
import app.carnetduo.data.ShapeKind
import app.carnetduo.data.Store
import app.carnetduo.view.hlPalette
import app.carnetduo.view.penPalette
import app.carnetduo.Prefs
import app.carnetduo.view.Tool
import app.carnetduo.view.Workspace
import kotlinx.coroutines.delay

@Composable
fun WorkspaceScreen(store: Store, id: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val ws = remember(id) { store.load(id)?.let { Workspace(context, store, it) } }
    if (ws == null) { LaunchedEffect(Unit) { onBack() }; return }
    val hostView = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(ws) { ws.attachOnyx(hostView.rootView); onDispose { ws.close() } }
    ws.plotDraft?.let { d -> PlotDialog(ws, d) }
    if (ws.stickerNaming) NameDialog(ws, "Enregistrer comme sticker", "") { name -> ws.stickerNaming = false; if (name != null) ws.saveLassoAsSticker(name) }
    if (ws.stickersOpen) StickersDialog(ws)
    LaunchedEffect(ws.tool, ws.width, ws.penColor, ws.hlColor, ws.layout, ws.split) { ws.updateOnyx() }
    BackHandler { if (!ws.backStep()) { ws.saveNow(); onBack() } }

    Column(Modifier.fillMaxSize()) {
        Toolbar(ws, onBack)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Panes(ws)
            ws.message?.let { msg ->
                LaunchedEffect(msg) { delay(3500); if (ws.message == msg) ws.message = null }
                Text(
                    msg, color = Color.White,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(24.dp)
                        .background(InkBlue, RoundedCornerShape(12.dp)).padding(horizontal = 18.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun Panes(ws: Workspace) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val portrait = maxHeight > maxWidth
        val total = if (portrait) constraints.maxHeight.toFloat() else constraints.maxWidth.toFloat()
        val showPdf = ws.layout != Layout.NOTES
        val showNotes = ws.layout != Layout.PDF
        val both = showPdf && showNotes
        val pdfW = if (both) ws.split else if (showPdf) 1f else 0.0001f
        val notesW = if (both) 1f - ws.split else if (showNotes) 1f else 0.0001f
        val divider = Modifier
            .background(Color(0xFFD3CFC5))
            .pointerInput(portrait, total) {
                detectDragGestures(onDragEnd = { ws.saveMeta() }) { change, drag ->
                    change.consume()
                    ws.setSplitRatio(ws.split + (if (portrait) drag.y else drag.x) / total)
                }
            }
        if (portrait) {
            Column(Modifier.fillMaxSize()) {
                PdfPane(ws, Modifier.weight(pdfW).fillMaxWidth())
                if (both) Box(divider.fillMaxWidth().height(14.dp)) { Grip(Modifier.align(Alignment.Center).size(48.dp, 5.dp)) }
                NotesPane(ws, Modifier.weight(notesW).fillMaxWidth())
            }
        } else {
            Row(Modifier.fillMaxSize()) {
                PdfPane(ws, Modifier.weight(pdfW).fillMaxHeight())
                if (both) Box(divider.fillMaxHeight().width(14.dp)) { Grip(Modifier.align(Alignment.Center).size(5.dp, 48.dp)) }
                NotesPane(ws, Modifier.weight(notesW).fillMaxHeight())
            }
        }
    }
}

/** Volet des notes, avec une barre d'actions flottante pour l'élément sélectionné. */
@Composable
private fun NotesPane(ws: Workspace, modifier: Modifier) {
    Box(modifier) {
        AndroidView({ ws.notesView }, Modifier.fillMaxSize())
        ws.graphTick
        val sel = ws.selectedPlot != null || ws.lasso != null || ws.selected != null || ws.selectedShape != null || ws.draftPoly != null || ws.selectedNode() != null || ws.selectedEdge() != null
        val modeName = when (ws.tool) {
            Tool.GRAPH -> "${ws.graphKind.glyph}  ${ws.graphKind.label}"
            Tool.SHAPE -> "${ws.shapeKind.glyph}  ${ws.shapeKind.label}"
            Tool.SELECT -> "✥  Sélection"
            Tool.ERASER -> if (ws.eraseArea) "⌫  Gomme par zone" else "⌫  Gomme par trait"
            else -> null
        }
        val canPaste = Clipboard.clip != null
        if (sel || modeName != null || canPaste) Row(
            Modifier.align(Alignment.TopCenter).padding(10.dp).onyxExclude(ws, "bar" + ws.hashCode())
                .horizontalScroll(rememberScrollState())
                .then(if (Prefs.eInk) Modifier.border(2.dp, Color.Black, RoundedCornerShape(16.dp)) else Modifier.shadow(6.dp, RoundedCornerShape(16.dp)))
                .background(Color.White, RoundedCornerShape(16.dp)).padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (!sel && modeName == null && canPaste) Btn("Coller") { ws.paste() }
            if (!sel && modeName != null) {
                Text(modeName, color = InkBlue, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 10.dp))
                if (ws.tool == Tool.SELECT && Clipboard.clip != null) Btn("Coller") { ws.paste() }
                Btn("✕ Retour au crayon") { ws.selectTool(Tool.PEN) }
            }
            if (ws.selectedPlot != null) {
                Btn("Modifier le graphe") { ws.editSelectedPlot() }
                Button(onClick = { ws.deleteSelectedPlot() }) { Text("Supprimer") }
            }
            if (ws.lasso != null) {
                Btn("Copier") { ws.copyLasso() }
                Btn("Couper") { ws.cutLasso() }
                Btn("Dupliquer") { ws.duplicateLasso() }
                Btn("★ Sticker") { ws.stickerNaming = true }
                if (Clipboard.clip != null) Btn("Coller") { ws.paste() }
                Button(onClick = { ws.deleteLasso() }) { Text("Supprimer") }
            }
            if (sel) Btn("✕") { ws.clearSelection() }
            if (ws.selected != null) Button(onClick = { ws.deleteSelected() }) { Text("Supprimer la capture") }
            if (ws.selectedShape != null) Button(onClick = { ws.deleteSelected() }) { Text("Supprimer la forme") }
            ws.graphTick
            ws.selectedNode()?.let { n ->
                if (ws.graphKind == GraphKind.AUTOMATON || n.initial) Btn("→ Initial", on = n.initial) { ws.toggleInitial() }
                if (ws.graphKind == GraphKind.AUTOMATON || n.final) Btn("◎ Final", on = n.final) { ws.toggleFinal() }
                Btn("−") { ws.resizeNode(1 / 1.2f) }
                Btn("+") { ws.resizeNode(1.2f) }
                Btn("Disposer en arbre") { ws.layoutSelectedTree() }
                Button(onClick = { ws.deleteGraphSelection() }) { Text("Supprimer le nœud") }
            }
            ws.selectedEdge()?.let { e ->
                Btn("→ Orientée", on = e.directed) { ws.toggleDirected() }
                Button(onClick = { ws.deleteGraphSelection() }) { Text("Supprimer l'arête") }
            }
            if (ws.draftPoly != null) Button(onClick = { ws.finishPolygon() }) { Text("Terminer le polygone") }
        }
    }
}

@Composable
private fun PdfPane(ws: Workspace, modifier: Modifier) {
    Box(modifier) {
        AndroidView({ ws.pdfView }, Modifier.fillMaxSize())
        if (ws.tool == Tool.SNIP) Row(
            Modifier.align(Alignment.TopCenter).padding(10.dp).onyxExclude(ws, "snipbar")
                .then(if (Prefs.eInk) Modifier.border(2.dp, Color.Black, RoundedCornerShape(16.dp)) else Modifier.shadow(6.dp, RoundedCornerShape(16.dp)))
                .background(Color.White, RoundedCornerShape(16.dp)).padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("⬚  Capture", color = InkBlue, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 10.dp))
            Btn("✕ Retour au crayon") { ws.selectTool(Tool.PEN) }
        }
        val n = ws.pdf?.pageCount ?: 0
        if (ws.pdfPageMode && n > 0) {
            Row(
                Modifier.align(Alignment.BottomCenter).padding(12.dp).onyxExclude(ws, "pdfnav")
                    .background(InkBlue.copy(alpha = 0.85f), RoundedCornerShape(24.dp)).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NavBtn("‹", ws.pdfPage > 0) { ws.pdfView.goToPage(ws.pdfPage - 1) }
                Text("${ws.pdfPage + 1} / $n", color = Color.White, fontSize = 16.sp, modifier = Modifier.padding(horizontal = 10.dp))
                NavBtn("›", ws.pdfPage < n - 1) { ws.pdfView.goToPage(ws.pdfPage + 1) }
            }
        }
    }
}

@Composable
private fun NavBtn(label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(52.dp).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = if (enabled) Color.White else Color(0x66FFFFFF), fontSize = 30.sp) }
}

@Composable
private fun Grip(m: Modifier) = Box(m.background(Color(0xFF9A968C), RoundedCornerShape(3.dp)))

@Composable
private fun Toolbar(ws: Workspace, onBack: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    val pickPdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) ws.attachPdf(it) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { if (it != null) ws.exportNotes(it) }

    Row(
        Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Btn("←  Cahiers", onClick = { ws.saveNow(); onBack() })
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(ws.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(150.dp).padding(horizontal = 6.dp))
            Sep()
            Btn("✎", on = ws.tool == Tool.PEN, big = true) { ws.selectTool(Tool.PEN) }
            Btn("▬", on = ws.tool == Tool.HIGHLIGHTER, big = true) { ws.selectTool(Tool.HIGHLIGHTER) }
            Box {
                var shapesMenu by remember { mutableStateOf(false) }
                Btn(ws.shapeKind.glyph + " ▾", on = ws.tool == Tool.SHAPE, big = true) {
                    if (ws.tool == Tool.SHAPE) shapesMenu = true else ws.selectTool(Tool.SHAPE)
                }
                DropdownMenu(expanded = shapesMenu, onDismissRequest = { shapesMenu = false }) {
                OnyxPause(ws)
                    ShapeKind.entries.forEach { k ->
                        DropdownMenuItem(
                            text = { Text("${k.glyph}   ${k.label}" + if (k == ShapeKind.POLYGON) " (touche chaque sommet)" else "") },
                            onClick = { ws.finishPolygon(); ws.shapeKind = k; shapesMenu = false },
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text((if (ws.dashed) "✓ " else "    ") + "Pointillés") }, onClick = { ws.toggleDashed(); shapesMenu = false })
                }
            }
            Box {
                var graphMenu by remember { mutableStateOf(false) }
                Btn(ws.graphKind.glyph + " ▾", on = ws.tool == Tool.GRAPH, big = true) {
                    if (ws.tool == Tool.GRAPH) graphMenu = true else ws.selectTool(Tool.GRAPH)
                }
                DropdownMenu(expanded = graphMenu, onDismissRequest = { graphMenu = false }) {
                OnyxPause(ws)
                    GraphKind.entries.forEach { k ->
                        DropdownMenuItem(
                            text = { Text((if (ws.graphKind == k) "✓ " else "    ") + "${k.glyph}   ${k.label}") },
                            onClick = { ws.graphKind = k; graphMenu = false },
                        )
                    }
                }
            }
            Box {
                var eraserMenu by remember { mutableStateOf(false) }
                Btn("⌫ ▾", on = ws.tool == Tool.ERASER, big = true) {
                    if (ws.tool == Tool.ERASER) eraserMenu = true else ws.selectTool(Tool.ERASER)
                }
                DropdownMenu(expanded = eraserMenu, onDismissRequest = { eraserMenu = false }) {
                OnyxPause(ws)
                    DropdownMenuItem(text = { Text((if (ws.eraseArea) "✓ " else "    ") + "Gomme par zone (efface seulement ce qu'elle touche)") }, onClick = { ws.eraseArea = true; eraserMenu = false })
                    DropdownMenuItem(text = { Text((if (!ws.eraseArea) "✓ " else "    ") + "Gomme par trait (efface le trait entier)") }, onClick = { ws.eraseArea = false; eraserMenu = false })
                    HorizontalDivider()
                    listOf("Petite", "Moyenne", "Grande").forEachIndexed { i, label ->
                        DropdownMenuItem(text = { Text((if (ws.eraserSize == i) "✓ " else "    ") + label) }, onClick = { ws.eraserSize = i; ws.eraseArea = true; eraserMenu = false })
                    }
                }
            }
            Btn("f(x)") { ws.newPlot() }
            Btn("★", big = true) { ws.stickersOpen = true }
            if (ws.hasPdf) Btn("⬚", on = ws.tool == Tool.SNIP, big = true) { ws.selectTool(Tool.SNIP) }
            Btn("✥ Sélection", on = ws.tool == Tool.SELECT) { ws.selectTool(Tool.SELECT) }
            Sep()
            val hl = ws.tool == Tool.HIGHLIGHTER
            val pal = if (hl) hlPalette() else penPalette()
            pal.forEachIndexed { i, c ->
                val on = i == (if (hl) ws.hlColor else ws.penColor)
                Box(
                    Modifier.padding(3.dp).size(30.dp)
                        .border(if (on) 3.dp else 1.dp, if (on) InkBlue else Color(0xFFD3CFC5), CircleShape)
                        .padding(4.dp).background(Color(c or 0xFF000000.toInt()), CircleShape)
                        .clickable {
                            if (hl) ws.hlColor = i
                            else {
                                ws.setPenColorIdx(i)
                                if (ws.tool != Tool.PEN && ws.tool != Tool.SHAPE && ws.selectedShape == null) ws.selectTool(Tool.PEN)
                            }
                        },
                )
            }
            Sep()
            listOf(2, 3, 4, 6, 8, 11, 14).forEachIndexed { i, h ->
                Box(
                    Modifier.size(36.dp).background(if (ws.width == i) InkBlue else Color.Transparent, RoundedCornerShape(10.dp)).clickable { ws.setWidthIdx(i) },
                    contentAlignment = Alignment.Center,
                ) { Box(Modifier.size(h.dp).background(if (ws.width == i) Color.White else InkBlue, CircleShape)) }
            }
            Sep()
            Btn("↶", enabled = ws.canUndo, big = true) { ws.undo() }
            Btn("↷", enabled = ws.canRedo, big = true) { ws.redo() }
            if (ws.hasPdf) {
                Sep()
                Btn("PDF", on = ws.layout == Layout.PDF) { ws.setLayoutMode(Layout.PDF) }
                Btn("Duo", on = ws.layout == Layout.SPLIT) { ws.setLayoutMode(Layout.SPLIT) }
                Btn("Notes", on = ws.layout == Layout.NOTES) { ws.setLayoutMode(Layout.NOTES) }
            }
        }
        Box {
            Btn("⋯", big = true) { menu = true }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                OnyxPause(ws)
                DropdownMenuItem(text = { Text("Ajouter une page de notes") }, onClick = { menu = false; ws.addNotePage() })
                DropdownMenuItem(
                    text = { Text((if (Prefs.handDrawn) "✓ " else "    ") + "Formes et graphes façon main levée") },
                    onClick = { menu = false; Prefs.updateHandDrawn(!Prefs.handDrawn); ws.refreshAll() },
                )
                DropdownMenuItem(
                    text = { Text((if (Prefs.eInk) "✓ " else "    ") + "Mode encre électronique (liseuse Boox…)") },
                    onClick = { menu = false; Prefs.updateEInk(!Prefs.eInk); ws.refreshAll() },
                )
                HorizontalDivider()
                Text("Papier des nouvelles pages", fontSize = 12.sp, color = Color(0xFF6F7685), modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                Paper.entries.forEach { p ->
                    DropdownMenuItem(text = { Text((if (ws.paper == p) "✓ " else "    ") + p.label) }, onClick = { ws.setDefaultPaper(p); menu = false })
                }
                HorizontalDivider()
                DropdownMenuItem(text = { Text(if (ws.hasPdf) "Remplacer le PDF" else "Joindre un PDF") }, onClick = { menu = false; pickPdf.launch(arrayOf("application/pdf")) })
                if (ws.hasPdf) DropdownMenuItem(
                    text = { Text(if (ws.pdfPageMode) "PDF : passer en défilement continu" else "PDF : passer en page par page") },
                    onClick = { menu = false; ws.setPdfPageModeOn(!ws.pdfPageMode) },
                )
                DropdownMenuItem(
                    text = { Text((if (ws.recognizeShapes) "✓ " else "    ") + "Reconnaître les formes (stylet maintenu)") },
                    onClick = { menu = false; ws.recognizeShapes = !ws.recognizeShapes },
                )
                DropdownMenuItem(text = { Text("Exporter les notes en PDF") }, onClick = { menu = false; export.launch("${ws.title} - notes.pdf") })
                DropdownMenuItem(text = { Text("Renommer le cahier") }, onClick = { menu = false; renaming = true })
            }
        }
    }
    HorizontalDivider(color = Color(0xFFD3CFC5))

    if (renaming) {
        var t by remember { mutableStateOf(ws.title) }
        OnyxPause(ws)
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Renommer le cahier") },
            text = { OutlinedTextField(t, { t = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { if (t.isNotBlank()) ws.rename(t.trim()); renaming = false }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Annuler") } },
        )
    }
}

@Composable
private fun Sep() = Box(Modifier.padding(horizontal = 6.dp).size(1.dp, 30.dp).background(Color(0xFFD3CFC5)))

@Composable
private fun Btn(label: String, on: Boolean = false, enabled: Boolean = true, big: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier
            .height(42.dp)
            .background(if (on) InkBlue else Color.Transparent, RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = if (big) 20.sp else 15.sp,
            color = when { on -> Color.White; !enabled -> Color(0xFFBBBBBB); else -> InkBlue },
        )
    }
}


/** Coupe l'écriture brute du stylet Boox tant que ce composant est affiché (menus, fenêtres). */
@Composable
fun OnyxPause(ws: Workspace) {
    DisposableEffect(Unit) { ws.onyx?.pause(true); onDispose { ws.onyx?.pause(false) } }
}

/** Zone que le stylet Boox ne doit pas dessiner (barres flottantes au-dessus des pages). */
@Composable
fun Modifier.onyxExclude(ws: Workspace, key: String): Modifier {
    if (ws.onyx == null) return this
    DisposableEffect(key) { onDispose { ws.onyxExcludes.remove(key); ws.updateOnyx() } }
    return this.onGloballyPositioned { c ->
        val b = c.boundsInWindow()
        val r = android.graphics.Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt())
        if (ws.onyxExcludes[key] != r) { ws.onyxExcludes[key] = r; ws.updateOnyx() }
    }
}


/** Fenêtre de saisie d'un graphe de fonction(s). */
@Composable
private fun PlotDialog(ws: Workspace, d: app.carnetduo.data.Plot) {
    OnyxPause(ws)
    var exprs by remember { mutableStateOf(d.exprs.joinToString("\n")) }
    var xmin by remember { mutableStateOf(fmtNum(d.xmin)) }
    var xmax by remember { mutableStateOf(fmtNum(d.xmax)) }
    var ymin by remember { mutableStateOf(fmtNum(d.ymin)) }
    var ymax by remember { mutableStateOf(fmtNum(d.ymax)) }
    var auto by remember { mutableStateOf(d.autoY) }
    var grid by remember { mutableStateOf(d.grid) }
    val lines = exprs.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val err = lines.firstNotNullOfOrNull { l -> app.carnetduo.view.exprError(l)?.let { "« $l » : $it" } }
    fun num(s: String) = s.replace(',', '.').trim().toDoubleOrNull()
    val x0 = num(xmin); val x1 = num(xmax); val y0 = num(ymin); val y1 = num(ymax)
    val rangeOk = x0 != null && x1 != null && x0 < x1 && (auto || (y0 != null && y1 != null && y0 < y1))
    AlertDialog(
        onDismissRequest = { ws.plotDraft = null },
        title = { Text("Graphe de fonction") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(exprs, { exprs = it }, label = { Text("y = … (une fonction par ligne)") },
                    placeholder = { Text("x^2 - 1\nsin(2x)\nexp(-x)") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                Text(err ?: "Exemples : x^2 - 1, 2sin(x), sqrt(x), ln(x), |x|, exp(-x^2), 1/x, pi, e",
                    color = if (err != null) Color(0xFFB9382F) else Color(0xFF6F7685), fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(xmin, { xmin = it }, label = { Text("x min") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(xmax, { xmax = it }, label = { Text("x max") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(auto, { auto = it }); Text("y automatique")
                    Spacer(Modifier.width(16.dp))
                    Checkbox(grid, { grid = it }); Text("Quadrillage")
                }
                if (!auto) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(ymin, { ymin = it }, label = { Text("y min") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(ymax, { ymax = it }, label = { Text("y max") }, singleLine = true, modifier = Modifier.weight(1f))
                }
            }
        },
        confirmButton = {
            Button(enabled = err == null && lines.isNotEmpty() && rangeOk, onClick = {
                val p = d.dup()
                p.exprs.clear(); p.exprs.addAll(lines)
                p.xmin = x0!!; p.xmax = x1!!; p.autoY = auto; p.grid = grid
                if (!auto) { p.ymin = y0!!; p.ymax = y1!! }
                ws.applyPlot(p)
            }) { Text("Tracer") }
        },
        dismissButton = { TextButton(onClick = { ws.plotDraft = null }) { Text("Annuler") } },
    )
}

private fun fmtNum(v: Double) = if (v == Math.rint(v)) v.toLong().toString() else v.toString()


@Composable
private fun NameDialog(ws: Workspace, title: String, initial: String, done: (String?) -> Unit) {
    OnyxPause(ws)
    var t by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = { done(null) },
        title = { Text(title) },
        text = { OutlinedTextField(t, { t = it }, label = { Text("Nom") }, placeholder = { Text("ex. Pendule, Automate a*b") }, singleLine = true) },
        confirmButton = { TextButton(onClick = { done(t.trim().ifEmpty { "Sticker" }) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = { done(null) }) { Text("Annuler") } },
    )
}

/** Bibliothèque de stickers : toucher un sticker le place dans la page de notes visible. */
@Composable
private fun StickersDialog(ws: Workspace) {
    OnyxPause(ws)
    val ctx = LocalContext.current
    val items = remember(ws.stickerVersion) { app.carnetduo.view.Stickers.list(ctx) }
    var renaming by remember { mutableStateOf<app.carnetduo.view.StickerInfo?>(null) }
    androidx.compose.ui.window.Dialog(onDismissRequest = { ws.stickersOpen = false }) {
        Column(
            Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(18.dp)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Stickers", fontWeight = FontWeight.SemiBold, fontSize = 20.sp, modifier = Modifier.weight(1f))
                Btn("✕") { ws.stickersOpen = false }
            }
            if (items.isEmpty()) Text(
                "Aucun sticker pour l'instant. Avec l'outil ✥ Sélection, entoure un dessin, puis touche « ★ Sticker » pour l'ajouter ici. " +
                    "Il sera disponible dans tous les cahiers.",
                color = Color(0xFF6F7685),
            )
            else androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                columns = androidx.compose.foundation.lazy.grid.GridCells.Adaptive(150.dp),
                modifier = Modifier.heightIn(max = 520.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(items.size) { i ->
                    val st = items[i]
                    val bmp = remember(st.id, ws.stickerVersion) { android.graphics.BitmapFactory.decodeFile(st.preview.path)?.asImageBitmap() }
                    Column(
                        Modifier.border(1.dp, Color(0xFFD3CFC5), RoundedCornerShape(12.dp)).padding(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(Modifier.fillMaxWidth().height(110.dp).clickable { ws.placeSticker(st.id) }, contentAlignment = Alignment.Center) {
                            if (bmp != null) androidx.compose.foundation.Image(bmp, st.name, Modifier.fillMaxSize())
                        }
                        Text(st.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                        Row {
                            Btn("Renommer") { renaming = st }
                            Btn("✕") { app.carnetduo.view.Stickers.delete(ctx, st.id); ws.stickerVersion++ }
                        }
                    }
                }
            }
        }
    }
    renaming?.let { st ->
        NameDialog(ws, "Renommer le sticker", st.name) { name ->
            if (name != null) { app.carnetduo.view.Stickers.rename(ctx, st.id, name); ws.stickerVersion++ }
            renaming = null
        }
    }
}
