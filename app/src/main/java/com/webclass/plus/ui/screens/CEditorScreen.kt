package com.webclass.plus.ui.screens

import android.util.AtomicFile
import android.webkit.WebView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.webclass.plus.ui.components.buildHighlightedText
import com.webclass.plus.util.CConsoleEvent
import com.webclass.plus.util.LocalCConsole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val MAX_SOURCE_BYTES = 192 * 1024
private val initialSource = """
    #include <stdio.h>

    int main(void) {
        puts("Hello, world!");
        return 0;
    }
""".trimIndent() + "\n"

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun CEditorScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val draft = remember(context) {
        AtomicFile(File(context.filesDir, "c-editor.c"))
    }
    var source by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val focus = LocalFocusManager.current
    var showTerminal by remember { mutableStateOf(false) }
    var createEngine by remember { mutableStateOf(false) }
    var executing by remember { mutableStateOf(false) }
    var terminalStatus by remember { mutableStateOf<String?>(null) }
    var output by remember { mutableStateOf("") }
    var stdin by remember { mutableStateOf("") }
    var inputLine by remember { mutableStateOf("") }
    var waitingForInput by remember { mutableStateOf(false) }
    val console = remember(context) {
        LocalCConsole(context) { event ->
            waitingForInput = event == CConsoleEvent.WaitingForInput ||
                (waitingForInput && event is CConsoleEvent.Output)
            when (event) {
                CConsoleEvent.Compiling -> {
                    executing = true
                    terminalStatus = "コンパイル中…"
                }
                CConsoleEvent.Running -> terminalStatus = "実行中…"
                CConsoleEvent.WaitingForInput -> terminalStatus = "入力待ち"
                is CConsoleEvent.Output -> output = (output + event.text).takeLast(MAX_SOURCE_BYTES)
                is CConsoleEvent.Completed -> {
                    executing = false
                    terminalStatus = when {
                        !event.compiledOnly -> "終了コード ${event.code}"
                        event.code == 0 -> "コンパイル成功"
                        else -> "コンパイルエラー"
                    }
                }
                is CConsoleEvent.Failed -> {
                    executing = false
                    terminalStatus = "実行エラー"
                    output += if (output.isEmpty()) event.message else "\n" + event.message
                    createEngine = false
                }
                CConsoleEvent.TimedOut -> {
                    executing = false
                    terminalStatus = "時間制限に達しました"
                }
                CConsoleEvent.Stopped -> {
                    executing = false
                    terminalStatus = "中断しました"
                }
            }
        }
    }
    val editorBackground = MaterialTheme.colorScheme.surface.copy(alpha = 1f)
    var highlighted by remember { mutableStateOf(AnnotatedString("")) }

    LaunchedEffect(source, editorBackground) {
        val code = source
        delay(70)
        highlighted = withContext(Dispatchers.Default) {
            if (code.length > MAX_SOURCE_BYTES) AnnotatedString(code) else {
                runCatching {
                    buildHighlightedText(code, "c", editorBackground.luminance() < 0.5f, editorBackground)
                }.getOrElse { AnnotatedString(code) }
            }
        }
    }
    val syntaxColors = remember(highlighted) {
        VisualTransformation { input ->
            TransformedText(
                if (highlighted.text == input.text) highlighted else input,
                OffsetMapping.Identity
            )
        }
    }

    suspend fun persist(value: String) = withContext(Dispatchers.IO) {
        val stream = draft.startWrite()
        try {
            stream.write(value.toByteArray())
            draft.finishWrite(stream)
        } catch (error: Exception) {
            draft.failWrite(stream)
            throw error
        }
    }

    LaunchedEffect(draft) {
        try {
            source = withContext(Dispatchers.IO) {
                try {
                    draft.readFully().toString(Charsets.UTF_8)
                } catch (_: java.io.FileNotFoundException) {
                    initialSource
                }
            }
            loaded = true
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            source = initialSource
            loaded = true
            snackbar.showSnackbar("下書きを開けませんでした")
        }
    }

    fun fileAction(success: String, action: suspend () -> Unit) {
        busy = true
        scope.launch {
            val notice = try {
                action()
                success
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                error.localizedMessage ?: "ファイル操作に失敗しました"
            } finally {
                busy = false
            }
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(notice, duration = SnackbarDuration.Short)
        }
    }

    fun execute(run: Boolean) {
        if (executing) return
        if (source.toByteArray().size > MAX_SOURCE_BYTES || stdin.toByteArray().size > MAX_SOURCE_BYTES) {
            scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar("ソースと標準入力はそれぞれ192 KBまでです")
            }
            return
        }
        focus.clearFocus()
        output = ""
        inputLine = ""
        showTerminal = true
        createEngine = true
        console.start(source, stdin, run)
    }

    fun submitInput(line: String?) {
        if (!console.sendInput(line)) return
        if (line != null) output = (output + line + "\n").takeLast(MAX_SOURCE_BYTES)
        inputLine = ""
        waitingForInput = false
        terminalStatus = "実行中…"
    }

    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) fileAction("ファイルを読み込みました") {
            val value = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.buffered()?.use { stream ->
                    val bytes = ByteArray(MAX_SOURCE_BYTES + 1)
                    var count = 0
                    while (count < bytes.size) {
                        val size = stream.read(bytes, count, bytes.size - count)
                        if (size < 0) break
                        count += size
                    }
                    require(count <= MAX_SOURCE_BYTES) { "読み込めるファイルは192 KBまでです" }
                    require((0 until count).none { bytes[it] == 0.toByte() }) { "UTF-8のCソースを選んでください" }
                    Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes, 0, count))
                        .toString().removePrefix("\uFEFF")
                } ?: error("ファイルを開けませんでした")
            }
            persist(value)
            source = value
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-c")) { uri ->
        if (uri != null) {
            val value = source
            fileAction("Cソースを書き出しました") {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(value.toByteArray()) }
                        ?: error("書き出し先を開けませんでした")
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 960.dp).fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { execute(run = true) }, enabled = loaded && !busy && source.isNotBlank()) {
                    Text("コンパイルして実行")
                }
                OutlinedButton(onClick = { execute(run = false) }, enabled = loaded && !busy && source.isNotBlank()) {
                    Text("コンパイル")
                }
                TextButton(onClick = { showTerminal = true }) { Text("コンソール") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { import.launch(arrayOf("*/*")) }, enabled = loaded && !busy) {
                    Text("ファイルを開く")
                }
                TextButton(onClick = {
                    val value = source
                    fileAction("下書きを保存しました") { persist(value) }
                }, enabled = loaded && !busy) { Text("下書き保存") }
                TextButton(onClick = { export.launch("main.c") }, enabled = loaded && !busy) { Text("書き出し") }
            }
            OutlinedTextField(
                value = source,
                onValueChange = { source = it },
                modifier = Modifier.fillMaxWidth().weight(1f),
                enabled = loaded && !busy,
                label = { Text("Cソース") },
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                visualTransformation = syntaxColors,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = editorBackground,
                    unfocusedContainerColor = editorBackground,
                    disabledContainerColor = editorBackground
                ),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false)
            )
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp))
        if (createEngine) {
            AndroidView(
                factory = { WebView(it).also(console::attach) },
                onReset = null,
                onRelease = console::dispose,
                modifier = Modifier.size(1.dp).alpha(0f).align(Alignment.TopStart)
            )
        }
    }

    if (showTerminal) {
        val scroll = rememberScrollState()
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        LaunchedEffect(scroll.maxValue) {
            if (scroll.maxValue != Int.MAX_VALUE) scroll.scrollTo(scroll.maxValue)
        }
        ModalBottomSheet(onDismissRequest = { showTerminal = false }, sheetState = sheet) {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp).imePadding()
                    .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("コンソール", style = MaterialTheme.typography.titleLarge)
                terminalStatus?.let { status ->
                    Text(status, style = MaterialTheme.typography.labelLarge)
                }
                Surface(
                    modifier = Modifier.fillMaxWidth().weight(1f).heightIn(min = 72.dp),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest
                ) {
                    SelectionContainer {
                        Text(
                            output.ifEmpty {
                                if (executing) "" else "標準出力とエラーがここに表示されます"
                            },
                            modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(12.dp),
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
                        )
                    }
                }
                if (executing) {
                    OutlinedTextField(
                        value = inputLine,
                        onValueChange = { if (it.length <= 8_192) inputLine = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("入力") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send, autoCorrectEnabled = false),
                        keyboardActions = KeyboardActions(onSend = {
                            if (waitingForInput) submitInput(inputLine)
                        })
                    )
                } else {
                    OutlinedTextField(
                        value = stdin,
                        onValueChange = { stdin = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("事前入力（任意）") },
                        maxLines = 3
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (executing) {
                        Button(onClick = { submitInput(inputLine) }, enabled = waitingForInput) { Text("送信") }
                        if (waitingForInput) {
                            TextButton(onClick = { submitInput(null) }) { Text("入力終了") }
                        }
                        OutlinedButton(onClick = console::stop) { Text("中断") }
                    } else {
                        Button(onClick = { execute(run = true) }, enabled = loaded && !busy && source.isNotBlank()) {
                            Text("実行")
                        }
                    }
                }
            }
        }
    }
}
