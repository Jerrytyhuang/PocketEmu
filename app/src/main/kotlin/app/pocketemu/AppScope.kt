package app.pocketemu

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** 不隨 Activity 結束而取消的背景工作（例如離開遊戲時寫入存檔） */
object AppScope : CoroutineScope by CoroutineScope(SupervisorJob() + Dispatchers.IO)
