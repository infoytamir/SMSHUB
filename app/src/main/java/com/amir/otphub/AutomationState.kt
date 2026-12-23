package com.amir.otphub

import android.util.Log
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * Process-wide state + rolling log for the Rida automation service, read by
 * the automation screen's ticker and written by the service/flow threads.
 */
object AutomationState {

    @Volatile var running: Boolean = false
    @Volatile var stage: String = "Idle"
    @Volatile var currentNumber: String = ""
    @Volatile var service: String = ""
    @Volatile var country: String = ""
    @Volatile var dialCode: String = ""
    @Volatile var numbersDone: Int = 0
    @Volatile var batchesDone: Int = 0
    @Volatile var otpsReceived: Int = 0
    @Volatile var failures: Int = 0
    @Volatile var lastError: String = ""
    @Volatile var startedAt: Long = 0L
    @Volatile var logVersion: Long = 0L

    private const val MAX_LOGS = 160
    private const val TAG = "RidaAutomation"
    private val logs = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun resetFor(service: String, country: String, dialCode: String, stage: String = "Shuru ho raha hai…") {
        running = true
        this.stage = stage
        currentNumber = ""
        this.service = service
        this.country = country
        this.dialCode = dialCode
        numbersDone = 0
        batchesDone = 0
        otpsReceived = 0
        failures = 0
        lastError = ""
        startedAt = System.currentTimeMillis()
        synchronized(logs) {
            logs.clear()
            logVersion++
        }
    }

    fun log(message: String) {
        Log.d(TAG, message)
        synchronized(logs) {
            val line = fmt.format(Date()) + "  " + message
            logs.addLast(line)
            while (logs.size > MAX_LOGS) logs.removeFirst()
            logVersion++
        }
    }

    fun snapshotLogs(): List<String> = synchronized(logs) { logs.toList() }
}
