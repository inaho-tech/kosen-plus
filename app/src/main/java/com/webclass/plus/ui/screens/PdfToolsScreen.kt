package com.webclass.plus.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.webclass.plus.util.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val pagesType = object : TypeToken<List<PdfEditPage>>() {}.type
private val editsType = object : TypeToken<Map<String, List<PdfTextEdit>>>() {}.type

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PdfToolsScreen(fromImages: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gson = remember { Gson() }
    var pageState by rememberSaveable { mutableStateOf("[]") }
    var editState by rememberSaveable { mutableStateOf("{}") }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var cameraFile by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf(false) }
    val pages: List<PdfEditPage> = remember(pageState) { gson.fromJson(pageState, pagesType) }
    val edits: Map<String, List<PdfTextEdit>> = remember(editState) { gson.fromJson(editState, editsType) }
    val selected = pages.firstOrNull { it.id == selectedId } ?: pages.firstOrNull()
    val pageEdits = edits[selected?.id].orEmpty()

    fun updatePages(value: List<PdfEditPage>) {
        pageState = gson.toJson(value)
    }

    fun fileWork(action: suspend () -> Unit) {
        busy = true
        message = null
        scope.launch {
            try {
                action()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                message = error.localizedMessage ?: "ファイル操作に失敗しました"
            } finally {
                busy = false
            }
        }
    }

    val openPdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) fileWork {
            val result = withContext(Dispatchers.IO) {
                val file = copyPdfInput(context, uri, "pdf")
                try {
                    readPdfPages(context, file)
                } catch (error: Exception) {
                    file.delete()
                    throw error
                }
            }
            val previous = pages.firstOrNull()?.source
            updatePages(result)
            selectedId = result.first().id
            editState = "{}"
            previous?.let { File(it).delete() }
        }
    }
    val importPhotos = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) fileWork {
            val images = withContext(Dispatchers.IO) {
                val copied = mutableListOf<PdfEditPage>()
                try {
                    uris.forEach { uri ->
                        copied.add(PdfEditPage(copyPdfInput(context, uri, "image").path, 0))
                    }
                    copied
                } catch (error: Exception) {
                    copied.forEach { File(it.source).delete() }
                    throw error
                }
            }
            updatePages(pages + images)
            selectedId = images.first().id
        }
    }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val captured = cameraFile?.let(::File)
        cameraFile = null
        if (captured != null && success && captured.length() > 0) {
            val page = PdfEditPage(captured.path, 0)
            updatePages(pages + page)
            selectedId = page.id
        } else captured?.delete()
    }
    fun openCamera() {
        val directory = File(context.cacheDir, "pdf-camera")
        try {
            check(directory.isDirectory || directory.mkdirs())
            val photo = File.createTempFile("photo-", ".jpg", directory)
            cameraFile = photo.path
            takePhoto.launch(FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", photo))
        } catch (_: Exception) {
            cameraFile?.let { File(it).delete() }
            cameraFile = null
            message = "カメラを起動できませんでした"
        }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) openCamera() else message = "撮影するにはカメラの権限が必要です"
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) fileWork {
            val replacements = withContext(Dispatchers.IO) { writeToolPdf(context, uri, pages, fromImages, edits) }
            message = when {
                edits.isEmpty() -> "PDFを保存しました"
                replacements == 0 -> "PDFを保存しました。置換できた文字はありません"
                else -> "PDFを保存しました。置換箇所は ${replacements} 件です"
            }
        }
    }

    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var previewError by remember { mutableStateOf(false) }
    LaunchedEffect(selected, fromImages, pageEdits) {
        preview = null
        previewError = false
        val page = selected ?: return@LaunchedEffect
        try {
            preview = withContext(Dispatchers.IO) { renderToolPage(context, page, fromImages, pageEdits) }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            previewError = true
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = 900.dp).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item("actions") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (fromImages) {
                        FilledTonalButton(
                            enabled = !busy,
                            onClick = {
                                if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                                    openCamera()
                                } else cameraPermission.launch(Manifest.permission.CAMERA)
                            }
                        ) { Text("撮影") }
                        FilledTonalButton(enabled = !busy, onClick = { importPhotos.launch(arrayOf("image/*")) }) {
                            Text("画像を追加")
                        }
                    } else {
                        FilledTonalButton(enabled = !busy, onClick = { openPdf.launch(arrayOf("application/pdf")) }) {
                            Text("PDFを開く")
                        }
                    }
                    Button(enabled = !busy && pages.isNotEmpty(), onClick = { save.launch(if (fromImages) "photos.pdf" else "edited.pdf") }) {
                        Text("PDFを保存")
                    }
                }
            }
            message?.let {
                item("message") { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
            if (pages.isEmpty()) {
                item("empty") {
                    Text(
                        if (fromImages) "撮影するか、保存済みの画像を追加してください。" else "編集するPDFを開いてください。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                }
            }
            if (selected != null) {
                item("preview") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("ページ ${pages.indexOf(selected) + 1} / ${pages.size}", style = MaterialTheme.typography.titleSmall)
                        Surface(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 440.dp),
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainer
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                val image = preview
                                if (image != null) {
                                    Image(image.asImageBitmap(), "選択したページのプレビュー", Modifier.fillMaxWidth(), contentScale = ContentScale.Fit)
                                } else if (previewError) {
                                    Text("プレビューを表示できません")
                                } else {
                                    Text("ページを読み込み中", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        if (!fromImages) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(enabled = !busy, onClick = { editing = true }) { Text("文字を置換") }
                                if (pageEdits.isNotEmpty()) {
                                    TextButton(enabled = !busy, onClick = { editState = gson.toJson(edits - selected.id) }) {
                                        Text("文字の変更を戻す")
                                    }
                                }
                            }
                        }
                    }
                }
            }
            itemsIndexed(pages, key = { _, page -> page.id }) { index, page ->
                Surface(
                    onClick = { selectedId = page.id },
                    shape = MaterialTheme.shapes.medium,
                    color = if (page == selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer
                ) {
                    ListItem(
                        headlineContent = { Text("ページ ${index + 1}") },
                        supportingContent = {
                            if (!fromImages || page.rotation != 0) {
                                Text(if (fromImages) "${page.rotation}°" else "元のページ ${page.index + 1}　${page.rotation}°")
                            }
                        },
                        trailingContent = {
                            Row {
                                IconButton(enabled = !busy && index > 0, onClick = {
                                    updatePages(pages.toMutableList().apply { add(index - 1, removeAt(index)) })
                                }) { Icon(Icons.Default.ArrowUpward, "上に移動") }
                                IconButton(enabled = !busy && index < pages.lastIndex, onClick = {
                                    updatePages(pages.toMutableList().apply { add(index + 1, removeAt(index)) })
                                }) { Icon(Icons.Default.ArrowDownward, "下に移動") }
                                IconButton(enabled = !busy, onClick = {
                                    updatePages(pages.toMutableList().apply { set(index, page.copy(rotation = (page.rotation + 90) % 360)) })
                                    selectedId = page.id
                                }) { Icon(Icons.Default.RotateRight, "右に90度回転") }
                                if (fromImages) {
                                    IconButton(enabled = !busy, onClick = {
                                        updatePages(pages - page)
                                        if (selectedId == page.id) selectedId = null
                                        File(page.source).delete()
                                    }) { Icon(Icons.Default.DeleteOutline, "画像を取り除く") }
                                }
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent)
                    )
                }
            }
        }
    }

    if (editing && selected != null) {
        var from by rememberSaveable(selected.id) { mutableStateOf("") }
        var to by rememberSaveable(selected.id) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("選択したページの文字を置換") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("選択したページで一致する文字を置換します。スキャン画像や、文字が分割されている箇所、対応しないフォントは置換できない場合があります。")
                    OutlinedTextField(from, { from = it }, label = { Text("置換前") }, singleLine = true)
                    OutlinedTextField(to, { to = it }, label = { Text("置換後（空欄で削除）") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(enabled = from.isNotEmpty() && from != to, onClick = {
                    editState = gson.toJson(edits + (selected.id to (pageEdits + PdfTextEdit(from, to))))
                    editing = false
                }) { Text("適用") }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("キャンセル") } }
        )
    }
}
