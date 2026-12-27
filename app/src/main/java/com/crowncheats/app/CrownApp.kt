package com.crowncheats.app

import android.app.Application
import com.crowncheats.app.core.AIController
import com.crowncheats.app.core.AdCloseLearner
import com.crowncheats.app.core.AccessibilityManager
import com.crowncheats.app.core.ActionController
import com.crowncheats.app.core.ActivityLogger
import com.crowncheats.app.core.AdvertisementDetector
import com.crowncheats.app.core.AutomationCoordinator
import com.crowncheats.app.core.GameDetector
import com.crowncheats.app.core.GamePerceptionEngine
import com.crowncheats.app.core.GameStateManager
import com.crowncheats.app.core.HelixPlayer
import com.crowncheats.app.core.ImageProcessor
import com.crowncheats.app.core.LearningEngine
import com.crowncheats.app.core.OCRProcessor
import com.crowncheats.app.core.ObjectDetectionEngine
import com.crowncheats.app.core.ReferenceStore
import com.crowncheats.app.core.RootDetectionManager
import com.crowncheats.app.core.RootScreenCapture
import com.crowncheats.app.core.SettingsManager
import com.crowncheats.app.core.TemplateMatcher
import com.crowncheats.app.core.StatisticsManager
import com.crowncheats.app.data.CrownDatabase
import org.opencv.android.OpenCVLoader

/** Application-wide wiring of all modules (manual dependency injection). */
class CrownApp : Application() {
    lateinit var settings: SettingsManager
    lateinit var logger: ActivityLogger
    lateinit var stats: StatisticsManager
    lateinit var gameState: GameStateManager
    lateinit var coordinator: AutomationCoordinator
    lateinit var closeLearner: AdCloseLearner
    val accessibility = AccessibilityManager
    lateinit var rootDetection: RootDetectionManager
    lateinit var references: ReferenceStore
    val captureStatus = kotlinx.coroutines.flow.MutableStateFlow(com.crowncheats.app.core.CaptureStatus())
    @Volatile var activeBackend = ""

    override fun onCreate() {
        super.onCreate()
        val cvOk = OpenCVLoader.initLocal()
        val dao = CrownDatabase.create(this).dao()
        settings = SettingsManager(this)
        logger = ActivityLogger(dao)
        stats = StatisticsManager(dao)
        gameState = GameStateManager()

        val image = ImageProcessor()
        val ads = AdvertisementDetector()
        val detector = GameDetector()
        closeLearner = AdCloseLearner(dao, image, logger)
        val perception = GamePerceptionEngine(image, OCRProcessor(), ObjectDetectionEngine(image), ads, detector, closeLearner)
        val learning = LearningEngine(dao)
        coordinator = AutomationCoordinator(
            settings, perception, ads, detector, AIController(learning, HelixPlayer(image)), learning,
            ActionController(stats, logger), gameState, stats, logger, image, closeLearner,
        )
        references = ReferenceStore(this)
        rootDetection = RootDetectionManager(RootScreenCapture(cacheDir), TemplateMatcher(references), settings, logger)
        rootDetection.refreshReferences()
        if (!cvOk) logger.log("OpenCV failed to initialise", "ERROR")
    }
}
