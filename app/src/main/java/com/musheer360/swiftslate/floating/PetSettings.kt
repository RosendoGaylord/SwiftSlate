package com.musheer360.swiftslate.floating

import android.content.Context
import com.musheer360.swiftslate.floating.engine.*
import com.musheer360.swiftslate.floating.engine.pack.*
import org.json.JSONObject

internal val petNames = listOf("Gemmy","Kitsu","Frost","Beep","Mochi","Cinder","Mist","Lotl")
internal fun Context.petPrefs() = getSharedPreferences("floating_pets", Context.MODE_PRIVATE)
internal fun Context.petProfile() = runCatching { JSONObject(petPrefs().getString("profile","{}") ?: "{}") }.getOrDefault(JSONObject())
internal fun JSONObject.petArt(d: Float, id: String, live: Boolean): PetArt {
    val p = optInt("color$id")
    return when (id) {
        "Gemmy" -> GemmyArt(d,p)
        "Kitsu" -> KitsuArt(d,p,optInt("tails",9))
        "Frost" -> FrostArt(d,p,optBoolean("axe",true))
        "Mochi" -> MochiArt(d,p,optBoolean("bell",true))
        "Cinder" -> CinderArt(d,p)
        "Mist" -> MistArt(d,p)
        "Lotl" -> LotlArt(d,p)
        "Beep" -> BeepArt(d,p)
        else -> runCatching {
            val pack = PetPacks.load(id.removePrefix("pack:")) ?: return BeepArt(d,0)
            SpritePetArt(d,pack,PackLook(
                look=optInt("look$id"), hue=optInt("hue$id").toFloat(),
                sat=optInt("sat$id",100)/100f, bright=optInt("bright$id")/100f,
                mirror=optBoolean("mirror$id"), speed=optInt("speed$id",100)/100f,
                nickname=optString("name$id")
            ),optInt("work",1),live)
        }.getOrElse { BeepArt(d,0) }
    }
}
internal fun JSONObject.tune() = PetTuning(
    restAfterS=optInt("rest",5).takeIf { it>0 }?.toFloat() ?: NEVER_S,
    sleepAfterS=optInt("sleep",50).takeIf { it>0 }?.toFloat() ?: NEVER_S,
    trickEvery=listOf(0f,2f,1f,0.45f)[optInt("tricks",2)],
    wander=optBoolean("wander",true), speech=optBoolean("speech",true),
    bubbleTime=optInt("time",100)/100f, agentReact=optBoolean("react",true),
    haptics=optBoolean("vibrate",true), effects=optBoolean("effects",true),
    idleFps=optInt("idle",30), moveFps=optInt("move",0)
)
