package com.musheer360.swiftslate.floating

import android.content.Context
import com.musheer360.swiftslate.api.GeminiClient
import com.musheer360.swiftslate.api.OpenAICompatibleClient
import com.musheer360.swiftslate.manager.KeyManager
import com.musheer360.swiftslate.service.CommandOutcome
import com.musheer360.swiftslate.service.runTextCommand
import com.musheer360.swiftslate.floating.engine.pack.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import java.io.File

internal suspend fun makePicturePet(ctx:Context,keys:KeyManager,description:String) = withContext(Dispatchers.IO) {
    val prompt="Draw an original cute pixel pet. Return ONLY 16 rows of 16 characters each. Use . transparent, K dark outline and eyes, W white, B blue, G green, R red, Y gold, P pink, V violet, O orange. Center the full body with a clear silhouette and expressive face. No markdown."
    val result=runTextCommand(ctx.applicationContext,keys,GeminiClient(),OpenAICompatibleClient(),prompt,description)
    val raw=(result as? CommandOutcome.Success)?.text ?: error("Check your AI provider and API key.")
    val rows=raw.lineSequence().map { it.trim().uppercase() }.filter { it.matches(Regex("[.KWBGRYPVO]{8,32}")) }.take(32).toList()
    require(rows.size>=8 && rows.any { row -> row.any { it!='.' } }) { "The model returned an invalid grid. Try a simpler description." }
    val palette=JSONObject()
    "KWBGRYPVO".toList().zip(listOf("#172137","#FFFFFF","#49BFFF","#44CB96","#F55759","#FFDB52","#FF91C8","#9472F8","#FF963D")).forEach { (k,v)->palette.put(k.toString(),v) }
    val pixels=JSONObject().put("palette",palette).put("frames",JSONArray().put(JSONArray(rows)))
    val args=JSONObject().put("id","pixel-"+System.currentTimeMillis()).put("name",description.take(24).trim())
        .put("pixel_art",true).put("animations",JSONObject().put("idle",JSONObject().put("pixels",pixels)))
    val dir=File(ctx.cacheDir,"pixel-"+System.nanoTime())
    try {
        val built=PackBuilder.build(ctx,args,null,null,dir)
        PetPacks.importFolder(dir,built.json,"SwiftSlate AI")
    } finally { dir.deleteRecursively() }
}
