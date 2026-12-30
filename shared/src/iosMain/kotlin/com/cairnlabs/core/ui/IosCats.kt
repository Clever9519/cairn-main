package com.cairnlabs.core.ui

/** Where the moving parts are: CatMoods.kt's frame, for Swift. */
data class IosCatFrame(
    val blink: Float,
    val tail: Float,
    val paw: Float,
    val jump: Float,
    val shadow: Float,
    val lookTurn: Float,
    val lookShift: Float,
)

/** P33.22: the eight moods for SwiftUI (`MoodCat.swift`): the same shapes, movement and rules as Android's. */
object IosCats {
    /** [mood]'s shapes in a 100 × 100 box, in the order they are painted. */
    fun shapes(mood: CatMood): List<CatFlatShape> = catFlat(mood)

    /** Whether [mood] moves: never asleep, with Reduce Motion, or off screen. */
    fun moves(mood: CatMood, reduceMotion: Boolean, onScreen: Boolean): Boolean =
        catMoves(mood, animationsOn = true, reduced = reduceMotion, onScreen = onScreen)

    /** The frame [ms] after it started moving. */
    fun frame(mood: CatMood, ms: Long): IosCatFrame = swift(catFrame(mood, ms))

    /** The source drawing itself, for a cat that stands still. */
    fun still(): IosCatFrame = swift(CatFrame())

    private fun swift(f: CatFrame) = IosCatFrame(f.blink, f.tail, f.paw, f.jump, f.shadow, f.lookTurn, f.lookShift)
}
