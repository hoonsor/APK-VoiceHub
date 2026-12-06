package tw.hoonsor.voicehub.panel

import android.app.PendingIntent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast

/** 快速設定磚「按鈕面板」：點一下開或關，磚的亮暗跟著面板狀態 */
class PanelTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            val on = PanelControl.showing.value
            state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            subtitle = if (on) "顯示中" else "關閉"
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        if (!PanelControl.showing.value && !PanelControl.canDraw(this)) {
            // 沒有懸浮視窗權限：收起通知列並開授權頁（從磚啟動畫面一定要用 startActivityAndCollapse）
            Toast.makeText(applicationContext, "按鈕面板要浮在其他 APP 上面，請允許「顯示在其他應用程式上層」後再按一次", Toast.LENGTH_LONG).show()
            val i = PanelControl.overlaySettingsIntent(this)
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(
                    PendingIntent.getActivity(this, 4, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
                )
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(i)
            }
            return
        }
        PanelControl.toggle(this)
        onStartListening()
    }
}
