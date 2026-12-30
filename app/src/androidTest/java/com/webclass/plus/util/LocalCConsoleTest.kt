package com.webclass.plus.util

import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class LocalCConsoleTest {
    @Test
    fun runsCFromPackagedAssetsThroughWebView() {
        val result = execute(
            """
            #include <stdio.h>
            int main(void) {
                int n;
                if (scanf("%d", &n) != 1) return 1;
                printf("%d\n", n * 2);
                return 0;
            }
            """.trimIndent(),
            stdin = "12\n"
        )
        assertEquals("24\n", result)
    }

    @Test
    fun readsMultipleLinesAndEofFromTheRunningConsole() {
        val prompts = mutableListOf<String>()
        val result = execute(
            """
            #include <stdio.h>
            int main(void) {
                char name[16];
                int n, c;
                printf("Name: ");
                if (scanf("%15s", name) != 1) return 1;
                printf("Number: ");
                if (scanf("%d", &n) != 1) return 2;
                printf("%s: %d\n", name, n * 2);
                printf("EOF: ");
                do { c = getchar(); } while (c == '\n');
                return c == EOF ? 0 : 3;
            }
            """.trimIndent()
        ) { console, output ->
            prompts += output
            when (prompts.size) {
                1 -> Handler(Looper.getMainLooper()).postDelayed({ console.sendInput("Kosen") }, 5_500)
                2 -> console.sendInput("12")
                3 -> console.sendInput(null)
            }
        }
        assertEquals(listOf("Name: ", "Name: Number: ", "Name: Number: Kosen: 24\nEOF: "), prompts)
        assertEquals("Name: Number: Kosen: 24\nEOF: ", result)
    }

    private fun execute(
        source: String,
        stdin: String = "",
        onInput: (LocalCConsole, String) -> Unit = { _, _ -> }
    ): String {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val done = CountDownLatch(1)
        val output = StringBuilder()
        var result: CConsoleEvent? = null
        lateinit var console: LocalCConsole
        lateinit var browser: WebView
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            console = LocalCConsole(context) { event ->
                when (event) {
                    is CConsoleEvent.Output -> output.append(event.text)
                    CConsoleEvent.Compiling, CConsoleEvent.Running -> Unit
                    CConsoleEvent.WaitingForInput -> onInput(console, output.toString())
                    else -> {
                        result = event
                        done.countDown()
                    }
                }
            }
            browser = WebView(context)
            console.attach(browser)
            console.start(source, stdin, run = true)
        }
        try {
            assertTrue("The local WebView worker did not complete", done.await(60, TimeUnit.SECONDS))
            assertEquals(CConsoleEvent.Completed(compiledOnly = false, code = 0), result)
            return output.toString()
        } finally {
            instrumentation.runOnMainSync { console.dispose(browser) }
        }
    }
}
