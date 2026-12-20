package com.example

import android.app.Application
import com.example.ai.AiRepository
import com.example.ai.JarvishHybridBrain
import com.example.ai.LocalPlaceholderAiRepository
import com.example.ai.UshaRemoteServerClient
import com.example.ai.UshaWebLookupClient
import com.example.automation.JarvishAppAndBuildHelper
import com.example.automation.JarvishMacroEngine
import com.example.data.local.JarvishDatabase
import com.example.data.local.PreferencesStore
import com.example.data.repository.JarvishRepository

class JarvishApp : Application() {
    val repository: JarvishRepository by lazy {
        val db = JarvishDatabase.getInstance(this)
        val prefs = PreferencesStore(this)
        JarvishRepository(db.jarvishDao(), prefs)
    }

    val aiRepository: AiRepository by lazy {
        LocalPlaceholderAiRepository()
    }

    val webLookupClient: UshaWebLookupClient by lazy {
        UshaWebLookupClient()
    }

    val remoteServerClient: UshaRemoteServerClient by lazy {
        UshaRemoteServerClient()
    }

    val settingsManager: UshaSettingsManager by lazy {
        UshaSettingsManager(this)
    }

    val learningAndServer: UshaLearningAndServer by lazy {
        UshaLearningAndServer(this, settingsManager, remoteServerClient)
    }

    val appAndBuildHelper: JarvishAppAndBuildHelper by lazy {
        JarvishAppAndBuildHelper(this)
    }

    val macroEngine: JarvishMacroEngine by lazy {
        JarvishMacroEngine(this, appAndBuildHelper)
    }

    val smartBrain: com.example.ai.JarvishSmartBrain by lazy {
        com.example.ai.JarvishSmartBrain(this, webLookupClient)
    }

    val systemExecutor: com.example.automation.JarvishSystemExecutor by lazy {
        com.example.automation.JarvishSystemExecutor(
            context = this,
            appAndBuildHelper = appAndBuildHelper,
            macroEngine = macroEngine,
        )
    }

    val pcLink: com.example.automation.JarvishPcLink by lazy {
        com.example.automation.JarvishPcLink(
            context = this,
            settingsManager = settingsManager,
        )
    }

    val masterOrchestrator: com.example.automation.JarvishMasterOrchestrator by lazy {
        com.example.automation.JarvishMasterOrchestrator(
            context = this,
            settingsManager = settingsManager,
            pcLink = pcLink,
        )
    }

    val crashAndWakeGuard: JarvishCrashAndWakeGuard by lazy {
        JarvishCrashAndWakeGuard(this)
    }

    val multiTouchMapper: com.example.services.JarvishMultiTouchMapper by lazy {
        com.example.services.JarvishMultiTouchMapper.getInstance(this)
    }

    val visionAnalyzer: com.example.ai.JarvishVisionAnalyzer by lazy {
        com.example.ai.JarvishVisionAnalyzer(this)
    }

    val hybridBrain: JarvishHybridBrain by lazy {
        JarvishHybridBrain(
            context = this,
            aiRepository = aiRepository,
            webLookupClient = webLookupClient,
            remoteServerClient = remoteServerClient,
            settingsManager = settingsManager,
            learningAndServer = learningAndServer,
            appAndBuildHelper = appAndBuildHelper,
            macroEngine = macroEngine,
            smartBrain = smartBrain,
            systemExecutor = systemExecutor,
            visionAnalyzer = visionAnalyzer,
            masterOrchestrator = masterOrchestrator,
            pcLink = pcLink,
        )
    }
}
