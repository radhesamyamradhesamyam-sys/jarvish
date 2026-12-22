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

    val appFactoryClient: com.example.automation.JarvishAppFactoryClient by lazy {
        com.example.automation.JarvishAppFactoryClient(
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

    val biometricVault: com.example.security.JarvishBiometricVault by lazy {
        com.example.security.JarvishBiometricVault(this)
    }

    val projectHub: com.example.automation.JarvishProjectAndDeviceHub by lazy {
        com.example.automation.JarvishProjectAndDeviceHub(
            context = this,
            orchestrator = masterOrchestrator,
            pcLink = pcLink,
        )
    }

    val dailyActionsHelper: com.example.automation.JarvishDailyActionsHelper by lazy {
        com.example.automation.JarvishDailyActionsHelper(this)
    }

    val screenActionPipeline: com.example.automation.JarvishScreenActionPipeline by lazy {
        com.example.automation.JarvishScreenActionPipeline(
            context = this,
            appHelper = appAndBuildHelper,
            macroEngine = macroEngine,
            multiTouchMapper = multiTouchMapper,
            dailyActionsHelper = dailyActionsHelper,
            biometricVault = biometricVault,
        )
    }

    val visionAnalyzer: com.example.ai.JarvishVisionAnalyzer by lazy {
        com.example.ai.JarvishVisionAnalyzer(this)
    }

    val geminiBrain: com.example.core.JarvishGeminiBrain by lazy {
        com.example.core.JarvishGeminiBrain(this)
    }

    val knowledgeBase: com.example.brain.JarvishKnowledgeBase by lazy {
        com.example.brain.JarvishKnowledgeBase(this)
    }

    val enterpriseMemoryHub: com.example.brain.JarvishEnterpriseMemoryHub by lazy {
        com.example.brain.JarvishEnterpriseMemoryHub(
            context = this,
            geminiBrain = geminiBrain,
            firebaseProjectId = "", // Optional: set your Firebase Project ID for REST cloud sync
            knowledgeBase = knowledgeBase,
        )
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
            dailyActionsHelper = dailyActionsHelper,
            masterOrchestrator = masterOrchestrator,
            pcLink = pcLink,
            appFactoryClient = appFactoryClient,
            geminiBrain = geminiBrain,
            biometricVault = biometricVault,
            projectHub = projectHub,
            screenActionPipeline = screenActionPipeline,
            enterpriseMemoryHub = enterpriseMemoryHub,
        )
    }
}
