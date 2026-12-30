package com.musheer360.swiftslate.floating.engine

/** Local dialogue adapter; deliberately independent of AntiGem's app and translation system. */
class PetLines(private val nickname: String = "Beep") {
    fun name() = nickname
    fun special2() = "Ta-da!"
    fun hello() = "Hello!"
    fun tap() = "Beep!"
    fun special() = "Zap!"
    fun eat() = "Yum!"
    fun wake() = "Ready!"
    fun work() = "Thinking..."
    fun done() = "Done!"
    fun grab() = "Here we go!"
    fun fling() = "Whee!"
    fun ouch() = "Ouch!"
    fun dizzy() = "Whoa!"
    fun angry() = "Hey!"
    fun dance() = "Dance!"
    fun nap() = "Zzz..."
    fun bye() = "See you!"
    companion object { val EMPTY = PetLines() }
}
