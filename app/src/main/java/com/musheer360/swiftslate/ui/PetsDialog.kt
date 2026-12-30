package com.musheer360.swiftslate.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.musheer360.swiftslate.floating.*
import com.musheer360.swiftslate.floating.engine.*
import com.musheer360.swiftslate.floating.engine.pack.*
import com.musheer360.swiftslate.floating.live.LiveReplyDiagnostics
import com.musheer360.swiftslate.manager.KeyManager
import kotlinx.coroutines.*
import org.json.JSONObject
import kotlin.math.roundToInt

@Composable
private fun Choices(title:String, labels:List<String>, index:Int, choose:(Int)->Unit) {
    Text(title,style=MaterialTheme.typography.titleSmall)
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        labels.forEachIndexed { i, label ->
            FilterChip(selected=i==index,onClick={choose(i)},label={Text(label)})
        }
    }
}

@Composable
private fun TogglePet(title:String, enabled:Boolean, change:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().clickable { change(!enabled) },verticalAlignment=Alignment.CenterVertically) {
        Text(title,Modifier.weight(1f))
        Switch(checked=enabled,onCheckedChange=change)
    }
}

@Composable
private fun PetRange(title:String, n:Int, low:Int, high:Int, change:(Int)->Unit) {
    Row { Text(title,Modifier.weight(1f)); Text("$n%",color=MaterialTheme.colorScheme.primary) }
    Slider(value=n.toFloat(),onValueChange={change(it.roundToInt())},valueRange=low.toFloat()..high.toFloat())
}

@Composable
private fun PetSection(title:String, body:@Composable ColumnScope.()->Unit) {
    Text(title,style=MaterialTheme.typography.titleMedium)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp),content=body)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PetSample(id:String, data:JSONObject, select:()->Unit, edit:()->Unit) {
    val density=LocalDensity.current.density
    val selected=data.optString("pet","Beep")==id
    val version by PetPacks.version.collectAsState()
    val sim=remember(id,density,version,data.optInt("color$id"),data.optInt("tails"),data.optBoolean("bell",true),data.optBoolean("axe",true),
        if(id.startsWith("pack:")) data.toString() else "") {
        PetSim(density).apply {
            boundsW=140f*density
            boundsH=120f*density
            tuning=PetTuning(wander=false,trickEvery=0f,restAfterS=2f)
            art=data.petArt(density,id,false)
            step(1f/60f)
        }
    }
    DisposableEffect(sim) { onDispose { sim.art=null } }
    LaunchedEffect(sim) { petLoop(sim) }
    Card(colors=CardDefaults.cardColors(containerColor=if(selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().combinedClickable(onClick={sim.waveHello();select()},onLongClick={sim.special()}).padding(8.dp),
            horizontalAlignment=Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().height(108.dp)) {
                Canvas(Modifier.fillMaxSize()) {
                    @Suppress("UNUSED_VARIABLE") val tick=sim.frame
                    sim.art?.let { drawPet(sim,it) }
                }
                TextButton(onClick=edit,modifier=Modifier.align(Alignment.TopEnd)) { Text("⚙") }
            }
            Text(data.optString("name$id").ifBlank { PetPacks.info(id.removePrefix("pack:"))?.name ?: id }, maxLines=1)
            TextButton(onClick={select();sim.onTap()}) { Text(if(selected) "✓ In use" else "Use") }
        }
    }
}

@Composable
internal fun PetsDialog(keys:KeyManager, dismiss:()->Unit) {
    val ctx=LocalContext.current
    LaunchedEffect(ctx) { PetPacks.init(ctx); PetStore.init(ctx) }
    val scope=rememberCoroutineScope()
    var data by remember { mutableStateOf(ctx.petProfile()) }
    fun set(k:String,v:Any) { data=JSONObject(data.toString()).put(k,v) }
    fun save() { ctx.petPrefs().edit().putString("profile",data.toString()).apply() }
    val packs by PetPacks.packs.collectAsState()
    val cats by PetStore.catalogs.collectAsState()
    val sources by PetStore.sources.collectAsState()
    var editing by remember { mutableStateOf<String?>(null) }
    var store by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf<Pair<String,CompletableDeferred<Boolean>>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    fun install(job:suspend ()->PetPacks.ImportResult) {
        if(busy) return
        busy=true
        message=""
        scope.launch {
            try {
                val result=job()
                set("pet","pack:"+result.info.id)
                message="Selected "+result.info.name+" · Tap Done to apply"
                store=false
            } catch(e:Exception) {
                if(e is CancellationException) throw e
                message=e.message?.take(180) ?: "Could not add pet"
            } finally { busy=false }
        }
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) install { PetPacks.importWithReview(ctx,uri) { manifest,notes,replacing,_ ->
            val answer=CompletableDeferred<Boolean>()
            withContext(Dispatchers.Main) {
                review=Pair((if(replacing) "Replace existing pet? " else "Import pet? ")+manifest.name+"\n"+manifest.author+" · "+manifest.license+"\n"+notes.joinToString("\n").take(300),answer)
            }
            answer.await()
        } ?: throw CancellationException("Import cancelled") }
    }
    Dialog(onDismissRequest=dismiss,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.systemBarsPadding().imePadding().padding(horizontal=16.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text("Pets",Modifier.weight(1f),style=MaterialTheme.typography.headlineSmall)
                    TextButton(onClick={save();ctx.petPrefs().edit().putLong("toggle",System.nanoTime()).apply()}) { Text("Show / hide") }
                    TextButton(onClick={save();dismiss()},enabled=!busy) { Text("Done") }
                }
                if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if(message.isNotBlank()) Text(message,Modifier.clickable { message="" },color=MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text("Enable SwiftSlate Accessibility. Type ?agent to toggle. Flick to throw, double tap to spin or hold for a special move.")
                    OutlinedButton(onClick={store=true;scope.launch { PetStore.refresh() }},modifier=Modifier.fillMaxWidth()) { Text("Pet Store · Browse community pets") }
                    (petNames+packs.map { "pack:"+it.id }).chunked(2).forEach { pair ->
                        Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                            pair.forEach { id ->
                                Box(Modifier.weight(1f)) { PetSample(id,data,{set("pet",id)},{editing=id}) }
                            }
                            if(pair.size==1) Spacer(Modifier.weight(1f))
                        }
                    }
                    PetSection("Picture pets") {
                        OutlinedButton(onClick={picker.launch(arrayOf("application/zip","application/x-zip-compressed","application/octet-stream"))},enabled=!busy) { Text("Import a pack · ZIP") }
                        Text("Describe an original pixel pet for your configured AI provider.",style=MaterialTheme.typography.bodySmall)
                        OutlinedTextField(description,{description=it.take(300)},label={Text("Pet description")})
                        Button(onClick={val prompt=description;install { makePicturePet(ctx,keys,prompt) }},enabled=!busy && description.isNotBlank()) { Text("Make one with AI") }
                    }
                    PetSection("Size & look") {
                        PetRange("Size",data.optInt("size",100),60,160){set("size",it)}
                        PetRange("Opacity",data.optInt("alpha",100),25,100){set("alpha",it)}
                    }
                    PetSection("Behaviour") {
                        Choices("Tricks on its own",listOf("Off","Rare","Normal","Often"),data.optInt("tricks",2)){set("tricks",it)}
                        TogglePet("Wander around",data.optBoolean("wander",true)){set("wander",it)}
                        val times=listOf(30,50,120,300,0)
                        Choices("Falls asleep after",listOf("30 s","50 s","2 min","5 min","Never"),times.indexOf(data.optInt("sleep",50))){set("sleep",times[it])}
                        TogglePet("Speech bubbles",data.optBoolean("speech",true)){set("speech",it)}
                        PetRange("Bubble time",data.optInt("time",100),50,300){set("time",it)}
                        for((k,label) in listOf("react" to "React to the agent","effects" to "Effects","vibrate" to "Vibrate on touch","typing" to "Hide while typing","outside" to "Show over other apps")) {
                            TogglePet(label,data.optBoolean(k,k!="typing")){set(k,it)}
                        }
                        Text("The pet stays visible during Live Reply so you can stop it.",style=MaterialTheme.typography.bodySmall)
                    }
                    PetSection("Battery & smoothness") {
                        val profiles=listOf(listOf(2,15,30,2),listOf(5,30,0,1),listOf(15,60,0,0),listOf(0,60,0,0))
                        val keysList=listOf("rest","idle","move","work")
                        Choices("Preset",listOf("Saver","Balanced","Lively","Always on"),profiles.indexOf(keysList.mapIndexed { i,k->data.optInt(k,profiles[1][i]) })){i->
                            keysList.forEachIndexed { j,k->set(k,profiles[i][j]) }
                        }
                        val rest=listOf(2,5,10,15,30,60,0)
                        Choices("Goes still after",listOf("2 s","5 s","10 s","15 s","30 s","1 min","Never"),rest.indexOf(data.optInt("rest",5))){set("rest",rest[it])}
                        val idle=listOf(15,20,30,60)
                        Choices("Floating FPS",idle.map{it.toString()},idle.indexOf(data.optInt("idle",30))){set("idle",idle[it])}
                        val move=listOf(30,60,0)
                        Choices("Moving FPS",listOf("30","60","Screen"),move.indexOf(data.optInt("move",0))){set("move",move[it])}
                        Choices("Picture pets while working",listOf("Full","Calm","Still"),data.optInt("work",1)){set("work",it)}
                    }
                    PetSection("Live Reply diagnostics") {
                        var diagText by remember { mutableStateOf(LiveReplyDiagnostics.latest(30)) }
                        Text("Stage metadata only — no chat messages, OCR text, contact names or replies are recorded.",style=MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick={diagText=LiveReplyDiagnostics.latest(30)}) { Text("Refresh") }
                            OutlinedButton(onClick={
                                val clip=android.content.ClipData.newPlainText("SwiftSlate LiveReply log",LiveReplyDiagnostics.snapshot())
                                ctx.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(clip)
                                message="Diagnostics copied to clipboard"
                            }) { Text("Copy log") }
                            TextButton(onClick={LiveReplyDiagnostics.clear();diagText=LiveReplyDiagnostics.latest(30)}) { Text("Clear") }
                        }
                        Surface(color=MaterialTheme.colorScheme.surfaceVariant,shape=MaterialTheme.shapes.small) {
                            Text(diagText,Modifier.fillMaxWidth().padding(8.dp),style=MaterialTheme.typography.bodySmall,fontFamily=androidx.compose.ui.text.font.FontFamily.Monospace)
                        }
                    }
                    TextButton(onClick={data=JSONObject()},modifier=Modifier.fillMaxWidth()) { Text("Restore defaults") }
                }
            }
        }
    }
    review?.let { (details,answer) ->
        fun finish(ok:Boolean) { review=null; answer.complete(ok) }
        AlertDialog(onDismissRequest={finish(false)},title={Text("Review pack")},text={Text(details)},
            confirmButton={TextButton(onClick={finish(true)}){Text("Continue")}},
            dismissButton={TextButton(onClick={finish(false)}){Text("Cancel")}})
    }
    editing?.let { id ->
        val pack=packs.firstOrNull { "pack:"+it.id==id }
        AlertDialog(onDismissRequest={editing=null},title={Text(pack?.name ?: id)},text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PetSample(id,data,{set("pet",id)},{})
                OutlinedTextField(data.optString("name$id"),{set("name$id",it.take(24))},singleLine=true,label={Text("Nickname")})
                if(pack==null) {
                    Choices("Colour",listOf("Original","2","3","4"),data.optInt("color$id")){set("color$id",it)}
                    if(id=="Kitsu") Choices("Tails",listOf("1","3","5","7","9"),data.optInt("tails",9)/2){set("tails",2*it+1)}
                    if(id=="Frost") TogglePet("Axe",data.optBoolean("axe",true)){set("axe",it)}
                    if(id=="Mochi") TogglePet("Bell",data.optBoolean("bell",true)){set("bell",it)}
                } else {
                    if(pack.looks.isNotEmpty()) Choices("Look",listOf("Original")+pack.looks,data.optInt("look$id")){set("look$id",it)}
                    Slider(data.optInt("hue$id").toFloat(),{set("hue$id",it.roundToInt())},valueRange=0f..360f)
                    Text("Hue "+data.optInt("hue$id")+"°")
                    PetRange("Saturation",data.optInt("sat$id",100),0,200){set("sat$id",it)}
                    PetRange("Brightness",data.optInt("bright$id"),-50,50){set("bright$id",it)}
                    PetRange("Speed",data.optInt("speed$id",100),50,200){set("speed$id",it)}
                    TogglePet("Mirror",data.optBoolean("mirror$id")){set("mirror$id",it)}
                    Text(pack.author+" · "+pack.license)
                }
            }
        },confirmButton={TextButton(onClick={set("pet",id);editing=null}) {Text("Use")}},
            dismissButton={TextButton(onClick={editing=null}) {Text("Close")}})
    }
    if(store && review==null) AlertDialog(onDismissRequest={store=false},title={Text("Pet Store")},text={
        androidx.compose.foundation.lazy.LazyColumn {
            item {
                if(cats.isEmpty() || cats.values.any { it.loading }) LinearProgressIndicator()
                cats.values.mapNotNull { it.error }.forEach { Text(it) }
            }
            val entries=PetStore.all(cats,sources)
            items(entries.size) { i ->
                val e=entries[i]
                Text(e.emoji+" "+e.name,style=MaterialTheme.typography.titleMedium)
                Text(e.description)
                Text(e.authors.joinToString()+" · "+e.license,style=MaterialTheme.typography.bodySmall)
                val state=PetStore.stateOf(e,packs)
                val label=when(state) {
                    PetStore.State.GET -> "Install"
                    PetStore.State.UPDATE -> "Update"
                    PetStore.State.INSTALLED -> "Installed"
                    PetStore.State.OTHER -> "Replace local pet"
                }
                Button(enabled=!busy && state!=PetStore.State.INSTALLED,onClick={install {
                    if(state==PetStore.State.OTHER) {
                        val answer=CompletableDeferred<Boolean>()
                        review=Pair("Replace the local copy of "+e.name+"?",answer)
                        if(!answer.await()) throw CancellationException("Cancelled")
                    }
                    PetStore.install(e).getOrThrow()
                }}) { Text(label+" · "+e.size/1024+" KB") }
            }
        }
    },confirmButton={TextButton(onClick={store=false}){Text("Close")}})
}
