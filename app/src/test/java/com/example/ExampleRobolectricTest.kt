package com.example

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.usb.UsbSwitcherViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("USB Switcher", appName)
  }

  @Test
  fun `app version is v1_3 and shown in first log line`() {
    assertEquals("1.3", BuildConfig.VERSION_NAME)
    assertEquals(4, BuildConfig.VERSION_CODE)
    val app = ApplicationProvider.getApplicationContext<Application>()
    val viewModel = UsbSwitcherViewModel(app)
    val firstLog = viewModel.uiState.value.logs.firstOrNull()
    assertTrue("First log entry must exist and include v1.3", firstLog != null && firstLog.title.contains("v1.3"))
  }
}
