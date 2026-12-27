package com.crowncheats.app

import android.app.Application
import com.crowncheats.app.core.AIController
import com.crowncheats.app.core.AccessibilityManager
import com.crowncheats.app.core.ActionController
import com.crowncheats.app.core.ActivityLogger
import com.crowncheats.app.core.AdvertisementDetector
import com.crowncheats.app.core.AutomationCoordinator
import com.crowncheats.app.core.GameDetector
import com.crowncheats.app.core.GamePerceptionEngine
import com.crowncheats.app.core.GameStateManager
import com.crowncheats.app.core.ImageProcessor
import com.crowncheats.app.core.LearningEngine
import com.crowncheats.app.core.OCRProcessor
import com.crowncheats.app.core.ObjectDetectionEngine
import com.crowncheats.app.core.SettingsManager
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
    val accessibility = AccessibilityManager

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
        val perception = GamePerceptionEngine(image, OCRProcessor(), ObjectDetectionEngine(image), ads, detector)
        val learning = LearningEngine(dao)
        coordinator = AutomationCoordinator(
            settings, perception, ads, detector, AIController(learning), learning,
            ActionController(stats, logger), gameState, stats, logger,
        )
        if (!cvOk) logger.log("OpenCV failed to initialise", "ERROR")
    }
}
