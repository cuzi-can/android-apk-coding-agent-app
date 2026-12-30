package dev.pocketagent

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION
import android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.launch
import java.io.File
import java.text.DateFormat
import java.util.Date

private val Dark = darkColorScheme(
    primary = Color(0xFFF2B84B), onPrimary = Color(0xFF2A1C00), primaryContainer = Color(0xFF3B2E12), onPrimaryContainer = Color(0xFFFFDFA3),
    background = Color(0xFF11151C), onBackground = Color(0xFFE9E7E0), surface = Color(0xFF11151C), onSurface = Color(0xFFE9E7E0),
    onSurfaceVariant = Color(0xFFA3A9B5), outline = Color(0xFF5B6270), outlineVariant = Color(0xFF2C323D), error = Color(0xFFFF9A8C),
    surfaceContainerLowest = Color(0xFF0D1016), surfaceContainerLow = Color(0xFF161B24), surfaceContainer = Color(0xFF1A202A),
    surfaceContainerHigh = Color(0xFF212834), surfaceContainerHighest = Color(0xFF2A3240), secondaryContainer = Color(0xFF2A3240), onSecondaryContainer = Color(0xFFE9E7E0),
)
private val Light = lightColorScheme(
    primary = Color(0xFF7D5400), onPrimary = Color.White, primaryContainer = Color(0xFFFFE2AE), onPrimaryContainer = Color(0xFF291A00),
    background = Color(0xFFFAFAF7), onBackground = Color(0xFF1A1D23), surface = Color(0xFFFAFAF7), onSurface = Color(0xFF1A1D23),
    onSurfaceVariant = Color(0xFF575D69), outline = Color(0xFF858B97), outlineVariant = Color(0xFFDADCE0), error = Color(0xFFB3261E),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF4F4F0), surfaceContainer = Color(0xFFEFEFEA),
    surfaceContainerHigh = Color(0xFFE9E9E4), surfaceContainerHighest = Color(0xFFE2E2DC), secondaryContainer = Color(0xFFE6E6E0), onSecondaryContainer = Color(0xFF1A1D23),
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val agent = (application as App).agent
        setContent { MaterialTheme(if (isSystemInDarkTheme()) Dark else Light) { Surface(Modifier.fillMaxSize()) { Root(agent) } } }
    }
}

@Composable
private fun Root(agent: Agent) {
    val state by agent.state.collectAsState()
    var settingsOpen by rememberSaveable { mutableStateOf(agent.settings.apiKey == null) }
    if (settingsOpen) {
        val canLeave = agent.settings.apiKey != null
        BackHandler(enabled = canLeave) { settingsOpen = false }
        SettingsScreen(agent, state) { settingsOpen = false }
    } else Chat(agent, state) { settingsOpen = true }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Chat(agent: Agent, state: UiState, openSettings: () -> Unit) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = { History(agent, state, visible = drawer.targetValue == DrawerValue.Open) { scope.launch { drawer.close() } } },
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(state.title.ifEmpty { "Pocket Agent" }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(shortPath(state.workspace), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.StartEllipsis)
                        }
                    },
                    navigationIcon = { IconButton({ scope.launch { drawer.open() } }) { Icon(Icons.Default.Menu, "Conversations") } },
                    actions = {
                        IconButton({ agent.newSession() }, enabled = !state.running) { Icon(Icons.Default.Add, "New conversation") }
                        IconButton(openSettings) { Icon(Icons.Default.Settings, "Settings") }
                    },
                )
            },
            bottomBar = {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Box(Modifier.navigationBarsPadding().imePadding()) {
                        val approval = state.approval
                        if (approval != null) key(approval) { ApprovalPanel(agent, approval) } else Composer(agent, state)
                    }
                }
            },
        ) { padding -> Transcript(agent, state, Modifier.padding(padding)) }
    }
}

@Composable
private fun Transcript(agent: Agent, state: UiState, modifier: Modifier) {
    if (state.items.isEmpty() && !state.running) return Welcome(agent, modifier)
    val list = rememberLazyListState()
    // Follow new output only while the user is already at the bottom.
    val atEnd by remember { derivedStateOf { !list.canScrollForward } }
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(list.isScrollInProgress) { if (list.isScrollInProgress) follow = false else if (atEnd) follow = true }
    LaunchedEffect(state.running) { if (state.running) follow = true }
    val rows = state.items.size + 1
    LaunchedEffect(rows, state.live.length, state.approval, follow) { if (follow) list.scrollToItem(rows - 1, Int.MAX_VALUE / 2) }

    LazyColumn(modifier.fillMaxSize(), list, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        items(state.items.size, contentType = { state.items[it]::class }) { ItemView(state.items[it], state) }
        item(key = "tail") {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (state.live.isNotEmpty()) Markdown(state.live)
                state.activity?.let {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text(it, Modifier.padding(start = 10.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (state.canRetry) OutlinedButton({ agent.retry() }) { Text("Retry") }
            }
        }
    }
}

@Composable
private fun Welcome(agent: Agent, modifier: Modifier) {
    val ideas = listOf(
        "Make a tip calculator app I can pin to my home screen",
        "Look through my Download folder and tell me what's taking up the most space",
        "Build a small touch game that works offline",
    )
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 32.dp)) {
        Text("What should we make?", style = MaterialTheme.typography.headlineSmall)
        Text("Claude can read, write and organise files on this phone, and build apps that run on it.",
            Modifier.padding(top = 8.dp, bottom = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        ideas.forEach { idea ->
            HorizontalDivider()
            Text(idea, Modifier.fillMaxWidth().clickable { agent.send(idea) }.padding(vertical = 16.dp))
        }
        HorizontalDivider()
    }
}

@Composable
private fun ItemView(item: Item, state: UiState) {
    val colors = MaterialTheme.colorScheme
    when (item) {
        is Item.User -> Box(Modifier.fillMaxWidth().padding(start = 40.dp), Alignment.CenterEnd) {
            SelectionContainer {
                Text(item.text, Modifier.background(colors.primaryContainer, RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)).padding(14.dp, 10.dp), color = colors.onPrimaryContainer)
            }
        }
        is Item.Reply -> SelectionContainer { Markdown(item.text) }
        is Item.Note -> Text(item.text, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        is Item.Info -> Text(item.text, color = if (item.isError) colors.error else colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        is Item.Tool -> ToolRow(item, state)
    }
}

@Composable
private fun ToolRow(item: Item.Tool, state: UiState) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    var open by rememberSaveable(item.id) { mutableStateOf(false) }
    val path = item.input["path"] as? String
    val made = item.output != null && !item.isError && path != null && item.name in setOf("write_file", "edit_file")
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colors.surfaceContainer)) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(toolTitle(item.name), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                Text(toolSubject(item.name, item.input), fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = if (open) 20 else 1, overflow = TextOverflow.Ellipsis)
            }
            val status = when { item.output == null -> if (state.running) "Running" else "Not run"; item.isError -> "Failed"; else -> null }
            if (status != null) Text(status, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium, color = if (item.isError) colors.error else colors.onSurfaceVariant)
        }
        if (open) {
            if (item.name in setOf("write_file", "edit_file")) DiffView(changeLines(item.name, item.input, null), Modifier.heightIn(max = 320.dp))
            if (!item.output.isNullOrBlank()) SelectionContainer {
                Text(item.output.take(6000), Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(12.dp),
                    fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant)
            }
        }
        if (made) {
            val full = if (path!!.startsWith("/")) path else File(state.workspace, path.removePrefix("~/")).path
            Row(Modifier.padding(start = 4.dp, bottom = 4.dp)) {
                TextButton({ PreviewActivity.open(context, full) }) { Text("Open") }
                if (PreviewActivity.isWebPage(full)) TextButton({ PreviewActivity.pin(context, full) }) { Text("Add to home screen") }
            }
        }
    }
}

private class DiffLine(val sign: Char, val text: String)

/** Trims the lines both versions share at the start and end, which is enough to show what an edit touches. */
private fun changeLines(name: String, input: Map<String, Any?>, before: String?): List<DiffLine> {
    val old = (if (name == "edit_file") input["old_string"] as? String else before)?.lines().orEmpty()
    val new = ((if (name == "edit_file") input["new_string"] else input["content"]) as? String).orEmpty().lines()
    var head = 0
    while (head < old.size && head < new.size && old[head] == new[head]) head++
    var tail = 0
    while (tail < old.size - head && tail < new.size - head && old[old.size - 1 - tail] == new[new.size - 1 - tail]) tail++
    return old.subList(head, old.size - tail).map { DiffLine('-', it) } + new.subList(head, new.size - tail).map { DiffLine('+', it) }
}

@Composable
private fun DiffView(lines: List<DiffLine>, modifier: Modifier = Modifier) {
    val dark = isSystemInDarkTheme()
    val removed = if (dark) Color(0xFF45211F) else Color(0xFFFFDEDA)
    val added = if (dark) Color(0xFF1B3A2A) else Color(0xFFD6F2DF)
    LazyColumn(modifier.fillMaxWidth()) {
        items(lines) {
            Text("${it.sign} ${it.text}", Modifier.fillMaxWidth().background(if (it.sign == '-') removed else added).padding(horizontal = 12.dp, vertical = 1.dp),
                fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp)
        }
    }
}

@Composable
private fun ApprovalPanel(agent: Agent, approval: Approval) {
    val colors = MaterialTheme.colorScheme
    var feedback by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        val question = when (approval.name) {
            "run_shell" -> "Run this command?"
            "write_file" -> if (approval.before != null || File(approval.path!!).exists()) "Replace this file?" else "Create this file?"
            "edit_file" -> "Make this edit?"
            else -> "Let Claude look here?"
        }
        Text(question, style = MaterialTheme.typography.titleMedium)
        approval.path?.let { Text(shortPath(it), Modifier.padding(top = 2.dp), fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = colors.onSurfaceVariant) }
        if (approval.outside) Text("This is outside the working folder.", Modifier.padding(top = 4.dp), color = colors.primary, style = MaterialTheme.typography.bodyMedium)
        val box = Modifier.padding(top = 12.dp).fillMaxWidth().heightIn(max = 260.dp).clip(RoundedCornerShape(8.dp)).background(colors.surfaceContainerHigh)
        when (approval.name) {
            "run_shell" -> Text(approval.input["command"] as String, box.verticalScroll(rememberScrollState()).padding(12.dp), fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)
            "write_file", "edit_file" -> DiffView(remember { changeLines(approval.name, approval.input, approval.before) }, box)
        }
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ agent.answer(approval, Decision.Allow) }) { Text("Allow") }
            if (approval.name == "run_shell" || approval.name.endsWith("_file") && approval.name != "read_file" && !approval.outside) {
                OutlinedButton({ agent.answer(approval, Decision.AllowAlways) }) { Text(if (approval.name == "run_shell") "Allow all commands" else "Allow all edits") }
            }
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(feedback, { feedback = it }, Modifier.weight(1f), placeholder = { Text("Or say what to do instead") }, maxLines = 3,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
            TextButton({ agent.answer(approval, Decision.Deny(feedback)) }, Modifier.padding(start = 4.dp)) { Text("Decline", color = colors.error) }
        }
    }
}

@Composable
private fun Composer(agent: Agent, state: UiState) {
    var text by rememberSaveable { mutableStateOf("") }
    var mode by remember { mutableStateOf(agent.settings.mode) }
    var menu by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    Column(Modifier.fillMaxWidth().padding(12.dp, 8.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            TextField(text, { text = it }, Modifier.weight(1f), placeholder = { Text("Ask Claude to do something") }, maxLines = 6, shape = RoundedCornerShape(22.dp),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
            Spacer(Modifier.width(8.dp))
            if (state.running) FilledTonalIconButton({ agent.stop() }, Modifier.size(52.dp), shape = CircleShape) { Icon(Icons.Default.Close, "Stop") }
            else FilledIconButton({
                if (Build.VERSION.SDK_INT >= 33) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
                focus.clearFocus() // closes the keyboard
                agent.send(text.trim()); text = ""
            }, Modifier.size(52.dp), enabled = text.isNotBlank(), shape = CircleShape) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box {
                TextButton({ menu = true }) { Text(mode.label, color = if (mode == Mode.AUTO) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) }
                DropdownMenu(menu, { menu = false }) {
                    Mode.entries.forEach { m ->
                        DropdownMenuItem({
                            Column(Modifier.padding(vertical = 8.dp)) {
                                Text(m.label, fontWeight = if (m == mode) FontWeight.Bold else FontWeight.Normal)
                                Text(m.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }, { mode = m; agent.settings.mode = m; menu = false })
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            val used = if (state.contextTokens > 0) "${maxOf(1, state.contextTokens / 1000)}k tokens · " else ""
            Text(used + agent.settings.model.label, Modifier.padding(end = 8.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun History(agent: Agent, state: UiState, visible: Boolean, close: () -> Unit) {
    var sessions by remember { mutableStateOf(emptyList<SessionInfo>()) }
    var deleting by remember { mutableStateOf<SessionInfo?>(null) }
    LaunchedEffect(visible) { if (visible) sessions = agent.sessions.list() }
    ModalDrawerSheet {
        Text("Conversations", Modifier.padding(20.dp), style = MaterialTheme.typography.titleLarge)
        if (sessions.isEmpty()) Text("Nothing here yet.", Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (state.running) Text("Stop the current task to switch.", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn {
            items(sessions, key = { it.id }) { s ->
                Row(Modifier.fillMaxWidth().clickable(enabled = !state.running) { agent.open(s.id); close() }.padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(s.updated)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton({ deleting = s }, enabled = !state.running) { Icon(Icons.Default.Delete, "Delete conversation", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
    }
    deleting?.let { s ->
        AlertDialog({ deleting = null }, title = { Text("Delete this conversation?") }, text = { Text("Files Claude made stay on your phone.") },
            confirmButton = { TextButton({ agent.delete(s.id); sessions = agent.sessions.list(); deleting = null }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(agent: Agent, state: UiState, done: () -> Unit) {
    val context = LocalContext.current
    val settings = agent.settings
    var hasKey by remember { mutableStateOf(settings.apiKey != null) }
    var key by remember { mutableStateOf("") }
    var model by remember { mutableStateOf(settings.model) }
    var effort by remember { mutableStateOf(settings.effort) }
    var access by remember { mutableStateOf(Storage.hasFullAccess(context)) }
    var picking by remember { mutableStateOf(false) }
    fun refreshAccess() {
        val now = Storage.hasFullAccess(context)
        // A chat that hasn't started yet should move to the shared folder as soon as it can.
        if (now != access && state.items.isEmpty()) agent.newSession()
        access = now
    }
    LifecycleResumeEffect(Unit) { refreshAccess(); onPauseOrDispose {} }
    val askStorage = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refreshAccess() }
    val dim = MaterialTheme.colorScheme.onSurfaceVariant

    Scaffold(topBar = {
        TopAppBar({ Text(if (hasKey) "Settings" else "Set up Pocket Agent") }, navigationIcon = { if (hasKey) IconButton(done) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
    }) { padding ->
        Column(Modifier.padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(20.dp, 8.dp)) {
            Heading("Anthropic API key")
            Text(if (hasKey) "A key is saved, encrypted on this phone." else "Pocket Agent talks to Claude with your own API key. Usage is billed to that key, separately from any Claude subscription.", color = dim)
            OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth().padding(top = 12.dp), label = { Text(if (hasKey) "Replace key" else "Paste your key") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ settings.apiKey = key; key = ""; hasKey = true }, enabled = key.isNotBlank()) { Text("Save key") }
                TextButton({ runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://platform.claude.com/settings/keys"))) } }) { Text("Get a key") }
            }

            Heading("File access")
            Text(if (access) "Claude can reach your shared storage: Downloads, photos, documents and other folders." else "Without this, Claude can only use Pocket Agent's own folder, and its files are deleted if you uninstall the app.", color = dim)
            if (!access) Button({
                if (Build.VERSION.SDK_INT >= 30) {
                    val own = Intent(ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
                    runCatching { context.startActivity(own) }.onFailure { context.startActivity(Intent(ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                } else askStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }, Modifier.padding(top = 8.dp)) { Text("Allow file access") }

            Heading("Working folder")
            Text(shortPath(Storage.workspace(context, settings.workspace).path), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
            if (access) TextButton({ picking = true }, enabled = !state.running, contentPadding = PaddingValues(0.dp)) { Text("Choose folder (starts a new conversation)") }

            Heading("Model")
            ModelChoice.entries.forEach { m ->
                Row(Modifier.fillMaxWidth().clickable { model = m; settings.model = m }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(model == m, { model = m; settings.model = m })
                    Column { Text(m.label); Text(m.detail, style = MaterialTheme.typography.bodySmall, color = dim) }
                }
            }
            Heading("Effort")
            Text("Higher is more thorough, slower and costs more.", color = dim)
            val levels = listOf("low" to "Low", "medium" to "Medium", "high" to "High", "xhigh" to "Extra")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                levels.forEachIndexed { i, (id, label) ->
                    SegmentedButton(effort == id, { effort = id; settings.effort = id }, SegmentedButtonDefaults.itemShape(i, levels.size), icon = {}) { Text(label) }
                }
            }
            if (hasKey) Button(done, Modifier.padding(vertical = 28.dp).fillMaxWidth()) { Text("Done") }
        }
    }
    if (picking) FolderPicker(Storage.workspace(context, settings.workspace), { picking = false }) { agent.setWorkspace(it.path); picking = false }
}

@Composable
private fun Heading(text: String) = Text(text, Modifier.padding(top = 24.dp, bottom = 6.dp), style = MaterialTheme.typography.titleMedium)

@Composable
private fun FolderPicker(start: File, dismiss: () -> Unit, choose: (File) -> Unit) {
    val top = remember { android.os.Environment.getExternalStorageDirectory() }
    var dir by remember { mutableStateOf(start) }
    val folders = remember(dir) { dir.listFiles { f -> f.isDirectory && !f.isHidden }.orEmpty().sortedBy { it.name.lowercase() } }
    AlertDialog(dismiss, title = { Text(shortPath(dir.path), style = MaterialTheme.typography.titleMedium) }, text = {
        LazyColumn(Modifier.height(320.dp).fillMaxWidth()) {
            if (dir.path != top.path && dir.isInside(top)) item { Text("↑ Up a level", Modifier.fillMaxWidth().clickable { dir = dir.parentFile ?: top }.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.primary) }
            items(folders) { f -> Text(f.name, Modifier.fillMaxWidth().clickable { dir = f }.padding(vertical = 12.dp)) }
            if (folders.isEmpty()) item { Text("No folders in here", Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }, confirmButton = { TextButton({ choose(dir) }) { Text("Use this folder") } }, dismissButton = { TextButton(dismiss) { Text("Cancel") } })
}

private fun shortPath(path: String) = path.replaceFirst("/storage/emulated/0", "Phone storage")

private fun toolTitle(name: String) = when (name) {
    "read_file" -> "Read"
    "list_dir" -> "List folder"
    "glob" -> "Find files"
    "grep" -> "Search in files"
    "write_file" -> "Write"
    "edit_file" -> "Edit"
    "run_shell" -> "Command"
    "web_search" -> "Web search"
    "web_fetch" -> "Web page"
    else -> name
}

private fun toolSubject(name: String, input: Map<String, Any?>): String = when (name) {
    "run_shell" -> input["command"]
    "glob", "grep" -> input["pattern"]
    "web_search" -> input["query"]
    "web_fetch" -> input["url"]
    else -> input["path"] ?: "Working folder"
}?.toString().orEmpty()
