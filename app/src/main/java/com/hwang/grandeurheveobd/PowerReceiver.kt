package com.hwang.grandeurheveobd

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * v1.3: USB(전원) 연결 시 자동 실행 / 분리 시 자동 종료.
 *
 * - 정적 리시버(AndroidManifest 등록)
 *   · ACTION_POWER_CONNECTED  → MainActivity 실행 (NEW_TASK | SINGLE_TOP | CLEAR_TOP)
 *   · ACTION_POWER_DISCONNECTED → 실행 중인 MainActivity 를 finishAndRemoveTask() 로 종료
 * - Android 6.0(API 23)에서는 정적 리시버가 두 브로드캐스트를 모두 받는다.
 * - Android 8+ 에서는 앱 실행 중 MainActivity 의 동적 리시버도 ACTION_POWER_DISCONNECTED 를 받아 종료한다.
 * - 설정 "전원 연결 시 자동 실행/종료" (grandeur_obd / power_auto, 기본 ON) 이 꺼져 있으면 아무것도 하지 않는다.
 */
class PowerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val prefs = context.getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(MainActivity.KEY_POWER_AUTO, true)) return
        when (intent.action) {
            Intent.ACTION_POWER_CONNECTED -> {
                val launch = Intent(context, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                    )
                }
                try {
                    context.startActivity(launch)
                } catch (e: Exception) {
                    // 백그라운드 활동 시작 제한 등으로 실행할 수 없으면 조용히 무시
                }
            }
            Intent.ACTION_POWER_DISCONNECTED -> {
                MainActivity.requestStopFromPower()
            }
        }
    }
}
