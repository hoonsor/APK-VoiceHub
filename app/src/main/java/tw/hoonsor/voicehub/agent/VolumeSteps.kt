package tw.hoonsor.voicehub.agent

import android.media.AudioDeviceInfo

/** 「音量調到 N%」的純計算（JVM 測試見 VolumeStepsTest） */
object VolumeSteps {
    /** 一格一格調最多幾下（ColorOS 媒體音量是 0～160，一下約 10） */
    const val MAX_STEPS = 40

    fun target(max: Int, percent: Int): Int = Math.round(max * percent.coerceIn(0, 100) / 100.0).toInt()

    /** 差在一格（細刻度時是最大值的 7% 以內）就算調到了；一格一格調時不一定剛好落在目標 */
    fun closeEnough(actual: Int, target: Int, max: Int): Boolean {
        if (actual == target) return true
        val tol = maxOf(1, max * 7 / 100)
        return max > 20 && kotlin.math.abs(actual - target) <= tol
    }

    /** 一格一格調時，已經到了或越過目標就停 */
    fun reached(actual: Int, target: Int, raising: Boolean): Boolean = if (raising) actual >= target else actual <= target

    fun outputLabel(types: List<Int>): String {
        if (types.isEmpty()) return "不明"
        return types.joinToString("＋") {
            when (it) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "藍牙"
                AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "有線耳機"
                AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> "USB 耳機"
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "手機喇叭"
                else -> "其他（$it）"
            }
        }
    }
}
