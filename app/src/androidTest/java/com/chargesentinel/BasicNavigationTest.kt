package com.chargesentinel

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BasicNavigationTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun startMonitoringIsVisibleBeforeAuthorizationAndLinksToSettings() {
        compose.onNodeWithText("监控").performClick()
        compose.onNodeWithText("开始监控").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("请在设置中导入授权并验证。").assertIsDisplayed()
        compose.onNodeWithText("前往设置").performClick()
        compose.onNodeWithText("导入授权").assertIsDisplayed()
    }

    @Test
    fun opensAllTabsAndKeepsMonitorSettings() {
        compose.onNodeWithText("充电设备").assertIsDisplayed()
        compose.onNodeWithText("配置监控").performClick()
        compose.onNodeWithText("监控配置").assertIsDisplayed()
        compose.onNodeWithTag("page-content").performScrollToNode(hasText("120 秒"))
        compose.onNodeWithText("120 秒").performClick()

        compose.onNodeWithText("历史").performClick()
        compose.onNodeWithText("活动记录").assertIsDisplayed()
        compose.onNodeWithText("设置").performClick()
        compose.onNodeWithText("查询授权").assertIsDisplayed()
        compose.onNodeWithText("监控").performClick()
        compose.onNodeWithTag("page-content").performScrollToNode(hasText("已关注 0 台 · 每 120 秒 · 120 分钟"))
        compose.onNodeWithText("已关注 0 台 · 每 120 秒 · 120 分钟").assertIsDisplayed()
        compose.onNodeWithText("总览").performClick()
        compose.onNodeWithText("充电设备").assertIsDisplayed()
    }
}
