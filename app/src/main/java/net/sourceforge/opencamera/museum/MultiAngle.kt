package net.sourceforge.opencamera.museum

/**
 * 多角度补拍策略（474）：同一目标允许多次按快门，photos.json 里同一
 * item_id 可有多条记录，用 [angleNote] 区分各条的拍摄角度意图。
 * 纯函数可 JVM 单测。
 */
object MultiAngle {

    /**
     * 一次快门的角度备注：
     * - 该目标第 1 张：空（首拍无需标注）；
     * - 高光超标提示在场时的补拍：标注侧转角（正对高光实时策略的「侧转 15°~30°」）；
     * - 其余补拍：按既有张数标注多角度序号。
     */
    fun angleNote(existingCount: Int, glareHintActive: Boolean): String = when {
        existingCount <= 0 -> ""
        glareHintActive -> "补拍·侧转15°~30°"
        else -> "补拍·多角度#${existingCount + 1}"
    }
}