package com.agentflow.ai

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import android.webkit.WebView
import android.webkit.WebViewClient
import android.content.Intent
import android.net.Uri
import com.agentflow.ai.data.AgentDatabase
import com.agentflow.ai.data.TaskEntity
import com.agentflow.ai.data.TaskRepository
import com.agentflow.ai.domain.ProviderPlanWorker
import com.agentflow.ai.domain.ImageGenerationWorker
import com.agentflow.ai.domain.TaskPlanner
import com.agentflow.ai.domain.BackendClient
import com.agentflow.ai.security.KeyVault
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.net.URI
import java.util.UUID
import org.json.JSONObject

private val Ink = Color(0xFF0A0F1C)
private val Card = Color(0xFF141D2F)
private val Raised = Color(0xFF1B263B)
private val Cyan = Color(0xFF44DADD)
private val White = Color(0xFFEFF4FF)
private val Muted = Color(0xFF99A9C2)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); setContent { AgentFlowApp() } }
}

class AgentViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = TaskRepository(AgentDatabase.get(app).tasks())
    private val vault = KeyVault(app)
    val tasks = repo.tasks.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private val _tools = MutableStateFlow<List<JSONObject>>(emptyList())
    val tools = _tools.asStateFlow()
    private fun backend(): BackendClient? {
        val url=vault.get("backend_url");val token=vault.get("backend_token")
        return if(url.isNullOrBlank()||token.isNullOrBlank()) null else runCatching { BackendClient(url,token,"android-local") }.getOrNull()
    }
    fun createTask(prompt: String) = viewModelScope.launch {
        val planned = TaskPlanner().plan(prompt)
        val id = UUID.randomUUID().toString()
        var task = TaskEntity(id, prompt.take(90), prompt, "Planned", planned.steps.mapIndexed { i, s -> "${i+1}. $s" }.joinToString("\n"))
        repo.add(task)
        if(planned.intent=="image_creation") {
            val endpoint=vault.get("endpoint");val key=vault.get("api_key")
            if(endpoint.isNullOrBlank() || key.isNullOrBlank()) { repo.add(task.copy(status="Waiting",plan="Add a compatible API key in AI Models to generate this image."));return@launch }
            task=task.copy(status="Queued",plan="Image generation queued.");repo.add(task)
            val work=OneTimeWorkRequestBuilder<ImageGenerationWorker>().setInputData(Data.Builder().putString(ImageGenerationWorker.KEY_TASK_ID,id).build()).build()
            WorkManager.getInstance(getApplication()).enqueueUniqueWork("agentflow-task-$id",ExistingWorkPolicy.KEEP,work)
            return@launch
        }
        if(planned.intent=="video_creation") { repo.add(task.copy(status="Waiting",plan="Video generation needs a video provider adapter. No video was generated."));return@launch }
        val endpoint = vault.get("endpoint"); val key = vault.get("api_key"); val model = vault.get("model")
        if (!endpoint.isNullOrBlank() && !key.isNullOrBlank() && !model.isNullOrBlank()) {
            task = task.copy(status = "Queued")
            repo.add(task)
            val work = OneTimeWorkRequestBuilder<ProviderPlanWorker>().setInputData(Data.Builder().putString(ProviderPlanWorker.KEY_TASK_ID,id).build()).build()
            WorkManager.getInstance(getApplication()).enqueueUniqueWork("agentflow-task-$id", ExistingWorkPolicy.KEEP, work)
            return@launch
        }
        val remote=backend()
        if(remote!=null) {
            repo.add(task.copy(status="Sending to backend"))
            val created=runCatching { remote.createTask(prompt) }.getOrElse { repo.add(task.copy(status="Backend error",plan="${task.plan}\n\n${it.message ?: "Could not submit task"}"));return@launch }
            val remoteId=created.optString("id").takeIf { it.isNotBlank() }
            repo.add(task.copy(status=created.optString("status","Pending"),plan=created.optJSONArray("plan")?.toString() ?: task.plan,remoteId=remoteId))
            return@launch
        }
    }
    fun delete(id: String) = viewModelScope.launch { repo.delete(id) }
    fun clear() = viewModelScope.launch { repo.clear() }
    fun cancel(task:TaskEntity)=viewModelScope.launch {
        if(task.remoteId!=null) {
            val result=backend()?.let { runCatching { it.cancel(task.remoteId) }.isSuccess } ?: false
            if(!result)return@launch
        }
        WorkManager.getInstance(getApplication()).cancelUniqueWork("agentflow-task-${task.id}")
        repo.add(task.copy(status="Cancelled"))
    }
    fun retry(task:TaskEntity)=viewModelScope.launch {
        if(task.remoteId!=null) {
            val api=backend() ?: return@launch
            val ok=runCatching { api.retry(task.remoteId) }.isSuccess
            if(ok) repo.add(task.copy(status="Pending"))
        } else createTask(task.prompt)
    }
    fun syncBackend()=viewModelScope.launch {
        val api=backend() ?: return@launch
        tasks.value.filter { it.remoteId!=null }.forEach { local -> runCatching { api.task(local.remoteId!!) }.onSuccess { remote ->
            val result=remote.opt("result")
            val plan=when(result){ is JSONObject -> result.optString("summary").ifBlank { result.optString("text").ifBlank { result.toString() } }; null -> remote.opt("plan")?.toString() ?: local.plan; else -> result.toString() }
            repo.add(local.copy(status=remote.optString("status",local.status),plan=remote.optString("error_message").ifBlank { plan }))
        } }
        refreshTools()
    }
    fun configureBackend(url:String,token:String) {
        require(token.trim().length>=32) { "Bearer token must be at least 32 characters" }
        BackendClient(url.trim(),token.trim(),"android-local")
        vault.put("backend_url",url.trim());vault.put("backend_token",token.trim())
    }
    suspend fun checkBackend()=backend()?.health()?.optString("status").orEmpty()
    fun backendConfigured()=backend()!=null
    fun refreshTools()=viewModelScope.launch { backend()?.let { api->runCatching { api.tools() }.onSuccess { arr->_tools.value=buildList { val a=arr.optJSONArray("tools") ?: arr.optJSONArray("data"); if(a!=null)for(i in 0 until a.length()) add(a.optJSONObject(i) ?: JSONObject()) } } } }
    fun addTool(name:String,url:String,onDone:(String?)->Unit)=viewModelScope.launch {
        val api=backend() ?: run { onDone("Configure the backend in Settings first");return@launch }
        runCatching { api.addTool(name,"website",url) }.onSuccess { onDone(null);refreshTools() }.onFailure { onDone(it.message ?: "Could not add tool") }
    }
    fun deleteTool(id:String,onDone:()->Unit)=viewModelScope.launch { backend()?.let { runCatching { it.deleteTool(id) } };onDone();refreshTools() }
    fun setToolEnabled(id:String,enabled:Boolean)=viewModelScope.launch { backend()?.let { runCatching { it.setToolEnabled(id,enabled) } };refreshTools() }
    fun inspectTool(tool:JSONObject)=viewModelScope.launch {
        val api=backend() ?: return@launch
        val result=runCatching { api.inspectTool(tool.optString("id")) }.getOrNull() ?: return@launch
        val id=result.optString("id");repo.add(TaskEntity(id,"Inspect ${tool.optString("name","site")}",tool.optString("website_url"),"Pending","Read public page text from ${tool.optString("website_url")}",remoteId=id))
    }
    fun saveProvider(endpoint: String, model: String, imageModel:String, key: String) {
        require(endpoint.startsWith("https://")) { "Use a secure HTTPS endpoint" }
        require(model.isNotBlank() && key.isNotBlank()) { "Enter a model name and API key" }
        val uri=URI(endpoint)
        require(uri.host!=null && uri.userInfo==null && uri.query==null && uri.fragment==null) { "Enter a valid HTTPS endpoint without credentials or query parameters" }
        vault.put("endpoint", endpoint); vault.put("model", model);vault.put("image_model",imageModel); vault.put("api_key", key)
    }
    fun clearProvider() { listOf("endpoint","model","image_model","api_key").forEach(vault::clear) }
    fun forgetBackend() { listOf("backend_url","backend_token").forEach(vault::clear) }
    fun providerLabel(): String = vault.get("endpoint")?.let { "Configured · $it" } ?: "No AI provider configured"
    suspend fun testProvider():String {
        val endpoint=vault.get("endpoint") ?: error("Save provider settings first")
        val model=vault.get("model") ?: error("Choose a model first")
        val key=vault.get("api_key") ?: error("Save an API key first")
        OpenAiCompatibleProvider().plan(endpoint,model,key,"Reply with the words: connection successful")
        return "Provider connection succeeded"
    }
}

@Composable private fun AgentFlowApp(vm: AgentViewModel = viewModel()) {
    val tasks by vm.tasks.collectAsState()
    val tools by vm.tools.collectAsState()
    var page by remember { mutableStateOf("Home") }
    MaterialTheme(colorScheme = darkColorScheme(background = Ink, surface = Card, primary = Cyan, onPrimary = Ink, onBackground = White, onSurface = White)) {
        Column(Modifier.fillMaxSize().background(Ink)) {
            Column(Modifier.fillMaxWidth().padding(horizontal=20.dp, vertical=14.dp)) {
                Text("◉  AgentFlow AI", color=Cyan, fontSize=21.sp, fontWeight=FontWeight.Bold)
                Text("FROM IDEA TO EXECUTION", color=Muted, fontSize=10.sp, letterSpacing=2.sp)
            }
            Text(page, color=White, fontSize=23.sp, fontWeight=FontWeight.Bold, modifier=Modifier.padding(horizontal=20.dp, vertical=10.dp))
            Box(Modifier.weight(1f)) {
                when(page) {
                    "Home" -> HomeScreen(tasks.take(3), vm, { page="AI Models" }, { page="Tools Hub" })
                    "Tasks" -> TaskScreen(tasks, vm)
                    "Browser" -> BrowserScreen()
                    "My Creations" -> LibraryScreen(tasks)
                    "AI Models" -> ModelsScreen(vm)
                    "Tools Hub" -> ToolsScreen(vm,tools)
                    else -> SettingsScreen(vm, { page="AI Models" })
                }
            }
            NavigationBar(containerColor=Card) {
                listOf("Home","Tasks","Browser","My Creations","Settings").forEach { item ->
                    NavigationBarItem(selected=page==item, onClick={page=item}, icon={Text(when(item){"Home"->"⌂";"Tasks"->"◷";"Browser"->"◎";"My Creations"->"▣";else->"⚙"},fontSize=18.sp)}, label={Text(if(item=="My Creations") "Files" else item, fontSize=9.sp)}, colors=NavigationBarItemDefaults.colors(selectedIconColor=Cyan,selectedTextColor=Cyan,indicatorColor=Raised,unselectedTextColor=Muted))
                }
            }
        }
    }
}

@Composable private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom=12.dp).background(Card,RoundedCornerShape(20.dp)).padding(16.dp), content=content)
}
@Composable private fun Section(title:String){Text(title,color=White,fontWeight=FontWeight.SemiBold,fontSize=16.sp,modifier=Modifier.padding(top=16.dp,bottom=8.dp))}
@Composable private fun ActionButton(text:String,onClick:()->Unit,modifier:Modifier=Modifier,primary:Boolean=true){Button(onClick=onClick,modifier=modifier,shape=RoundedCornerShape(16.dp),colors=ButtonDefaults.buttonColors(containerColor=if(primary) Cyan else Raised,contentColor=if(primary) Ink else White)){Text(text,fontWeight=FontWeight.Bold)}}

@Composable private fun HomeScreen(recent:List<TaskEntity>,vm:AgentViewModel,onModels:()->Unit,onTools:()->Unit) {
    var prompt by remember { mutableStateOf("") }; var error by remember { mutableStateOf<String?>(null) };var confirmImage by remember{mutableStateOf(false)}
    LazyColumn(contentPadding=PaddingValues(horizontal=18.dp, vertical=8.dp)) {
        item { Text("Your idea, in motion.",color=White,fontSize=25.sp,fontWeight=FontWeight.Bold);Text("Describe an outcome. AgentFlow will turn it into clear steps.",color=Muted,fontSize=14.sp,modifier=Modifier.padding(top=6.dp,bottom=16.dp)) }
        item { Panel {
            OutlinedTextField(value=prompt,onValueChange={prompt=it;error=null},placeholder={Text("Write your idea… / اكتب فكرتك هنا",color=Muted)},minLines=4,modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(16.dp),colors=OutlinedTextFieldDefaults.colors(focusedBorderColor=Cyan,unfocusedBorderColor=Raised,focusedTextColor=White,unfocusedTextColor=White))
            error?.let { Text(it,color=Color(0xFFFF8686),fontSize=12.sp) }
            Text("✦  General task                           ◈  Auto tool",color=Muted,fontSize=12.sp,modifier=Modifier.padding(vertical=12.dp))
            ActionButton("Plan task  →",{if(prompt.isBlank())error="Describe what you want to accomplish" else if(TaskPlanner().plan(prompt).intent=="image_creation")confirmImage=true else {vm.createTask(prompt.trim());prompt=""}},Modifier.fillMaxWidth())
        } }
        item { Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){ ActionButton("✧ Image Studio",{prompt="Create an image: "},Modifier.weight(1f),false);ActionButton("▣ Video Studio",{prompt="Create a video: "},Modifier.weight(1f),false) } }
        item { Section("Recent tasks") }
        if(recent.isEmpty()) item { Panel { Text("Your planned work will appear here.",color=Muted) } }
        items(recent,key={it.id}) { TaskRow(it,{vm.delete(it.id)}) }
        item { Section("Quick access") }
        item { Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){ActionButton("AI Models",onModels,Modifier.weight(1f),false);ActionButton("Tools Hub",onTools,Modifier.weight(1f),false)} }
    }
    if(confirmImage)AlertDialog(onDismissRequest={confirmImage=false},title={Text("Generate one image?")},text={Text("This sends your prompt to the configured image provider. The provider may charge your account. No image will be requested until you continue.")},confirmButton={TextButton(onClick={confirmImage=false;vm.createTask(prompt.trim());prompt=""}){Text("Continue")}},dismissButton={TextButton(onClick={confirmImage=false}){Text("Cancel")}})
}

@Composable private fun TaskRow(task:TaskEntity,onDelete:()->Unit,onCancel:(()->Unit)?=null,onRetry:(()->Unit)?=null) { var confirm by remember { mutableStateOf(false) }; var confirmCancel by remember { mutableStateOf(false) }; val context=LocalContext.current; Panel {
    Row(verticalAlignment=Alignment.CenterVertically){Text(task.title,color=White,fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f));Text(task.status,color=Cyan,fontSize=11.sp);TextButton(onClick={confirm=true}){Text("Delete",color=Muted)}}
    Text(task.plan,color=Muted,fontSize=12.sp,lineHeight=18.sp,modifier=Modifier.padding(top=10.dp))
    if(task.resultUri!=null)TextButton(onClick={runCatching{context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(task.resultUri),"image/png").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))}}){Text("Open generated image",color=Cyan)}
    if(onCancel!=null || onRetry!=null) Row(horizontalArrangement=Arrangement.spacedBy(8.dp),modifier=Modifier.padding(top=8.dp)) {
        if(onCancel!=null && task.status !in listOf("Completed","Failed","Cancelled")) TextButton(onClick={confirmCancel=true}){Text("Cancel",color=Cyan)}
        if(onRetry!=null && task.status in listOf("Failed","Cancelled","Backend error","Waiting")) TextButton(onClick=onRetry){Text("Retry",color=Cyan)}
    }
}; if(confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("Delete task?")},text={Text("This removes the local task record.")},confirmButton={TextButton(onClick={confirm=false;onDelete()}){Text("Delete")}},dismissButton={TextButton(onClick={confirm=false}){Text("Keep")}});if(confirmCancel)AlertDialog(onDismissRequest={confirmCancel=false},title={Text("Cancel task?")},text={Text("The remote task may stop before returning a result.")},confirmButton={TextButton(onClick={confirmCancel=false;onCancel?.invoke()}){Text("Cancel task")}},dismissButton={TextButton(onClick={confirmCancel=false}){Text("Keep running")}}) }
@Composable private fun TaskScreen(tasks: List<TaskEntity>, vm: AgentViewModel) {
    var confirmClear by remember { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(18.dp)) {
        item {
            Panel {
                Text("Task Center", color = White, fontWeight = FontWeight.Bold)
                Text("Tasks are saved locally and can sync status with your backend.", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                if (tasks.isNotEmpty()) TextButton(onClick = { confirmClear = true }) { Text("Clear task history", color = Cyan) }
            }
        }
        item { TextButton(onClick = { vm.syncBackend() }) { Text("Refresh remote tasks", color = Cyan) } }
        if (tasks.isEmpty()) item { Panel { Text("No tasks yet. Start with an idea on Home.", color = Muted) } }
        items(tasks, key = { it.id }) { task -> TaskRow(task, { vm.delete(task.id) }, { vm.cancel(task) }, { vm.retry(task) }) }
    }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("Clear task history?") }, text = { Text("This removes all task records stored on this phone. Remote jobs are not deleted.") }, confirmButton = { TextButton(onClick = { confirmClear = false; vm.clear() }) { Text("Clear") } }, dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Keep") } })
}
@Composable private fun ModelsScreen(vm:AgentViewModel) {
    val scope=rememberCoroutineScope();var confirmTest by remember{mutableStateOf(false)}
    var endpoint by remember { mutableStateOf("https://api.openai.com/v1/chat/completions") };var model by remember { mutableStateOf("gpt-4o-mini") };var imageModel by remember { mutableStateOf("gpt-image-2.6-flare") };var key by remember { mutableStateOf("") };var status by remember { mutableStateOf(vm.providerLabel()) }
    Column(Modifier.fillMaxSize().padding(18.dp)) {
        Panel { Text("OpenAI-compatible API",color=White,fontWeight=FontWeight.Bold);Text("Task plans use chat completions. Image Studio uses the configured image model. Provider requests may incur charges; your key is encrypted on this device.",color=Muted,fontSize=13.sp,modifier=Modifier.padding(top=6.dp)) }
        OutlinedTextField(endpoint,{endpoint=it},label={Text("HTTPS endpoint")},modifier=Modifier.fillMaxWidth().padding(bottom=8.dp))
        OutlinedTextField(model,{model=it},label={Text("Model name")},modifier=Modifier.fillMaxWidth().padding(bottom=8.dp))
        OutlinedTextField(imageModel,{imageModel=it},label={Text("Image model")},modifier=Modifier.fillMaxWidth().padding(bottom=8.dp))
        OutlinedTextField(key,{key=it},label={Text("API key")},visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),modifier=Modifier.fillMaxWidth().padding(bottom=12.dp))
        ActionButton("Save securely",{status=runCatching{vm.saveProvider(endpoint.trim(),model.trim(),imageModel.trim(),key);"Provider saved securely"}.getOrElse{it.message ?: "Could not save"}},Modifier.fillMaxWidth())
        TextButton(onClick={confirmTest=true}){Text("Test chat provider",color=Cyan)}
        TextButton(onClick={vm.clearProvider();status="Provider credentials removed"}){Text("Delete saved provider credentials",color=Color(0xFFFF8888))}
        Text(status,color=Muted,fontSize=12.sp,modifier=Modifier.padding(top=12.dp))
    }
    if(confirmTest)AlertDialog(onDismissRequest={confirmTest=false},title={Text("Send a provider test?")},text={Text("This sends a short test prompt to your configured chat API and may incur a small provider charge.")},confirmButton={TextButton(onClick={confirmTest=false;scope.launch{status=runCatching{vm.testProvider()}.getOrElse{it.message ?: "Connection failed"}}}){Text("Test")}},dismissButton={TextButton(onClick={confirmTest=false}){Text("Cancel")}})
}
@Composable private fun ToolsScreen(vm: AgentViewModel, tools: List<JSONObject>) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(Unit) { vm.refreshTools() }
    LazyColumn(contentPadding = PaddingValues(18.dp)) {
        item {
            Panel {
                Text("AI Tools Hub", color = White, fontWeight = FontWeight.Bold)
                Text("Add HTTPS sites to a private allowlist. Inspection reads public page text only; sign-ins and protected pages are not automated.", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
            }
        }
        item { OutlinedTextField(name, { name = it }, label = { Text("Tool name") }, modifier = Modifier.fillMaxWidth()) }
        item { OutlinedTextField(url, { url = it }, label = { Text("HTTPS website URL") }, modifier = Modifier.fillMaxWidth()) }
        item { ActionButton("Add tool", { status = ""; vm.addTool(name.trim(), url.trim()) { status = it ?: "Tool added" } }, Modifier.fillMaxWidth()) }
        if (status.isNotBlank()) item { Text(status, color = Muted, modifier = Modifier.padding(8.dp)) }
        items(tools, key = { it.optString("id") }) { tool ->
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tool.optString("name"), color = White, fontWeight = FontWeight.Bold)
                        Text(tool.optString("website_url"), color = Muted, fontSize = 12.sp)
                    }
                    Switch(checked = tool.optBoolean("enabled", true), onCheckedChange = { vm.setToolEnabled(tool.optString("id"), it) }, colors = SwitchDefaults.colors(checkedThumbColor = Cyan))
                }
                Row {
                    TextButton(onClick = { vm.inspectTool(tool) }) { Text("Inspect public page", color = Cyan) }
                    TextButton(onClick = { deleting = tool }) { Text("Delete", color = Color(0xFFFF8888)) }
                }
            }
        }
    }
    deleting?.let { tool ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete tool?") }, text = { Text("${tool.optString("name")} will be removed from the allowlist.") },
            confirmButton = { TextButton(onClick = { deleting = null; vm.deleteTool(tool.optString("id")) {} }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Keep") } })
    }
}
@Composable private fun LibraryScreen(tasks:List<TaskEntity>){val context=LocalContext.current;val results=tasks.filter{it.status=="Completed"};LazyColumn(contentPadding=PaddingValues(18.dp)){item{Panel{Text("My Creations",color=White,fontWeight=FontWeight.Bold);Text("Completed task plans, inspected public pages, and generated images are saved here.",color=Muted,fontSize=13.sp,modifier=Modifier.padding(top=8.dp))}};if(results.isEmpty())item{Panel{Text("No completed results yet.",color=Muted)}};items(results,key={it.id}){Panel{Text(it.title,color=White,fontWeight=FontWeight.Bold);Text(it.plan,color=Muted,fontSize=12.sp,lineHeight=18.sp,modifier=Modifier.padding(top=8.dp));it.resultUri?.let{uri->TextButton(onClick={runCatching{context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri),"image/png").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))}}){Text("Open image",color=Cyan)}}}}}}
@Composable private fun SettingsScreen(vm:AgentViewModel,onModels:()->Unit){
    val context= LocalContext.current
    val vault= remember { KeyVault(context) }
    val scope= rememberCoroutineScope()
    var backendUrl by remember { mutableStateOf(vault.get("backend_url") ?: "") }
    var backendToken by remember { mutableStateOf("") }
    var status by remember { mutableStateOf(if(vm.backendConfigured()) "Backend configured" else "Backend not configured") }
    Column(Modifier.fillMaxSize().padding(18.dp)) {
        Panel { Text("Privacy & settings",color=White,fontWeight=FontWeight.Bold);Text("Provider credentials use AES-GCM encrypted preferences with a key stored in Android Keystore. The browser blocks HTTP and disables JavaScript.",color=Muted,fontSize=13.sp,modifier=Modifier.padding(top=8.dp));Text(vm.providerLabel(),color=Cyan,fontSize=12.sp,modifier=Modifier.padding(top=12.dp)) }
        ActionButton("Manage AI provider",onModels,Modifier.fillMaxWidth(),false)
        Section("Self-hosted backend")
        Text("Use HTTPS and a private single-user backend. The token is stored encrypted on this phone.",color=Muted,fontSize=12.sp,modifier=Modifier.padding(bottom=8.dp))
        OutlinedTextField(backendUrl,{backendUrl=it},label={Text("Backend base URL")},placeholder={Text("https://your-server.example")},modifier=Modifier.fillMaxWidth())
        OutlinedTextField(backendToken,{backendToken=it},label={Text("Bearer token")},visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),modifier=Modifier.fillMaxWidth().padding(top=8.dp))
        ActionButton("Save and connect",{runCatching { vm.configureBackend(backendUrl,backendToken);status="Saved. Checking connection…";scope.launch { status=runCatching { "Backend status: ${vm.checkBackend()}" }.getOrElse { "Connection failed: ${it.message}" } } }.onFailure { status=it.message ?: "Invalid backend settings" }},Modifier.fillMaxWidth().padding(top=10.dp))
        Text(status,color=Muted,fontSize=12.sp,modifier=Modifier.padding(top=8.dp))
        TextButton(onClick={vm.forgetBackend();backendToken="";status="Backend credentials removed"}){Text("Disconnect and remove token",color=Color(0xFFFF8888))}
    }
}
@Composable private fun BrowserScreen(){var address by remember{mutableStateOf("")};var url by remember{mutableStateOf("")};var message by remember{mutableStateOf<String?>(null)}
    Column(Modifier.fillMaxSize().padding(12.dp)){Row(verticalAlignment=Alignment.CenterVertically){OutlinedTextField(address,{address=it},label={Text("HTTPS address")},modifier=Modifier.weight(1f));TextButton(onClick={val raw=address.trim();val target=if(raw.startsWith("https://"))raw else if(!raw.contains("."))"https://www.google.com/search?q="+java.net.URLEncoder.encode(raw,"UTF-8") else "https://$raw";val parsed=runCatching{URI(target)}.getOrNull();if(parsed!=null && parsed.scheme=="https" && parsed.host!=null && parsed.userInfo==null && (parsed.port==-1 || parsed.port==443)){url=target;message=null}else message="Enter a valid public HTTPS URL"}){Text("Open")}};message?.let{Text(it,color=Color.Red)}
        if(url.isNotEmpty()) AndroidView(factory={ctx->WebView(ctx).apply{settings.javaScriptEnabled=false;settings.allowFileAccess=false;settings.allowContentAccess=false;webViewClient=object:WebViewClient(){override fun shouldOverrideUrlLoading(view:WebView,request:android.webkit.WebResourceRequest)=request.url.scheme!="https"};loadUrl(url)}},modifier=Modifier.weight(1f).fillMaxWidth())
    }
}
