package com.jev.probe.play

internal enum class Pose { IDLE, PET, POKE, SNEAK, CAUGHT, INNOCENT }
internal enum class Trick { HEAD, BELLY, FISH }

internal data class Beat(
    val pose: Pose,
    val ms: Int,
    val line: String,
    val squash: Float = 0f,
    val tilt: Float = 0f
)

internal fun Trick.script(variant: Int): List<Beat> = when (this) {
    Trick.HEAD -> listOf(
        Beat(Pose.IDLE, 120, "嗯？", .03f, -3f),
        Beat(Pose.PET, 460, "呼噜……", -.025f, -4f),
        Beat(Pose.PET, 470, if (variant % 2 == 0) "再摸一下，就一下。" else "谁黏你了？手先别走。", .025f, 3f),
        Beat(Pose.IDLE, 360, "皮崽悄悄往你手边挪了挪。", 0f, -2f)
    )
    Trick.BELLY -> listOf(
        Beat(Pose.POKE, 190, "呜哇！", .14f, 4f),
        Beat(Pose.POKE, 330, "别碰！那里是……", -.05f, -2f),
        Beat(Pose.SNEAK, 420, "……我的秘密仓库。", 0f, 2f),
        Beat(Pose.INNOCENT, 500, if (variant % 2 == 0) "鱼？哪有鱼。" else "这是肚子自己长出来的。")
    )
    Trick.FISH -> listOf(
        Beat(Pose.SNEAK, 520, "（瞄一眼）", .045f, 3f),
        Beat(Pose.CAUGHT, 360, "……", -.05f, -3f),
        Beat(Pose.CAUGHT, 370, "你看见了？"),
        Beat(Pose.INNOCENT, 690, if (variant % 2 == 0) "我？我在给鱼做拉伸。" else "它自己跑我怀里的。"),
        Beat(Pose.IDLE, 440, "小鱼溜了。皮崽假装什么都没发生。", .045f, 3f)
    )
}

internal data class ActingBeat(val beat: Beat, val progress: Float, val index: Int)

internal fun List<Beat>.at(elapsed: Long): ActingBeat? {
    var remaining = elapsed.coerceAtLeast(0)
    for ((index, beat) in withIndex()) {
        if (remaining < beat.ms) return ActingBeat(beat, (remaining.toFloat() / beat.ms), index)
        remaining -= beat.ms
    }
    return null
}
