package org.bindx.client

import android.content.Context
import android.os.DeadObjectException
import app.cash.turbine.test
import java.util.concurrent.atomic.AtomicInteger
import org.bindx.core.AudioChunk
import org.bindx.core.BindXError
import org.bindx.core.IAudioStreamCallback
import org.bindx.core.IBindXService
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BindXClientTest {

    private val mockContext = mockk<Context>(relaxed = true)
    private val mockService = mockk<IBindXService>(relaxed = true)

    @Test
    fun testPromptReceivesTokensViaPipeAndFinishesNormally() = runTest {
        val callbackSlot = slot<IInferenceCallback>()
        val requestSlot = slot<InferenceRequest>()

        every {
            mockService.streamInference(capture(requestSlot), capture(callbackSlot))
        } answers {
            val pipe = org.bindx.core.TokenPipeHelper.createPipe()
            val writer = org.bindx.core.TokenPipeWriter(org.bindx.core.TokenPipeHelper.openOutputStream(pipe[1]))
            Thread {
                writer.writeChunk("Hello")
                writer.writeChunk(" world")
                writer.writeComplete("STOP".length, 2, 100L, "STOP")
                writer.close()
            }.start()
            pipe[0]
        }

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        client.prompt("Hi").test {
            assertEquals("Hello", awaitItem())
            assertEquals(" world", awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun testPromptDrainAssertionFailsOnCountMismatch() = runTest {
        val callbackSlot = slot<IInferenceCallback>()

        every {
            mockService.streamInference(any(), capture(callbackSlot))
        } answers {
            val pipe = org.bindx.core.TokenPipeHelper.createPipe()
            val writer = org.bindx.core.TokenPipeWriter(org.bindx.core.TokenPipeHelper.openOutputStream(pipe[1]))
            Thread {
                writer.writeChunk("Hello")
                // Only 1 chunk written, but completionTokens says 5
                writer.writeComplete(2, 5, 100L, "STOP")
                writer.close()
            }.start()
            pipe[0]
        }

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        client.prompt("Hi").test {
            assertEquals("Hello", awaitItem())
            val err = awaitError()
            assertTrue(err is BindXException)
            assertEquals(org.bindx.core.BindXError.ERROR_PIPE_TRUNCATED, (err as BindXException).errorCode)
        }
    }

    @Test
    fun testPromptTruncatedPipeThrowsPrematureEof() = runTest {
        every {
            mockService.streamInference(any(), any())
        } answers {
            val pipe = org.bindx.core.TokenPipeHelper.createPipe()
            val writer = org.bindx.core.TokenPipeWriter(org.bindx.core.TokenPipeHelper.openOutputStream(pipe[1]))
            Thread {
                writer.writeChunk("Half response")
                // Closes without writeComplete
                writer.close()
            }.start()
            pipe[0]
        }

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        client.prompt("Hi").test {
            assertEquals("Half response", awaitItem())
            val err = awaitError()
            assertTrue(err is BindXException)
            assertEquals(org.bindx.core.BindXError.ERROR_PIPE_TRUNCATED, (err as BindXException).errorCode)
        }
    }

    @Test
    fun testPromptPropagatesInBandError() = runTest {
        val callbackSlot = slot<IInferenceCallback>()

        every {
            mockService.streamInference(any(), capture(callbackSlot))
        } answers {
            val pipe = org.bindx.core.TokenPipeHelper.createPipe()
            val writer = org.bindx.core.TokenPipeWriter(org.bindx.core.TokenPipeHelper.openOutputStream(pipe[1]))
            Thread {
                writer.writeError(403, "Modality disabled")
                writer.close()
            }.start()
            pipe[0]
        }

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        client.prompt("Hi").test {
            val error = awaitError()
            assertTrue(error is BindXException)
            assertEquals(403, (error as BindXException).errorCode)
        }
    }

    @Test
    fun testWorkerCrashedFailsTurnAndKeepsDaemonConnection() = runTest {
        val callbackSlot = slot<IInferenceCallback>()
        val calls = AtomicInteger(0)
        every { mockService.serviceVersion } returns 7
        every {
            mockService.streamInference(any(), capture(callbackSlot))
        } answers {
            val pipe = org.bindx.core.TokenPipeHelper.createPipe()
            if (calls.incrementAndGet() == 1) {
                callbackSlot.captured.onError(BindXError.ERROR_WORKER_CRASHED, "inference worker died")
                pipe[1].close()
            } else {
                val writer = org.bindx.core.TokenPipeWriter(org.bindx.core.TokenPipeHelper.openOutputStream(pipe[1]))
                Thread {
                    writer.writeChunk("ok")
                    writer.writeComplete(1, 1, 10L, "STOP")
                    writer.close()
                }.start()
            }
            pipe[0]
        }

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)
        assertEquals(DaemonConnectionState.CONNECTED, client.connectionState)

        client.prompt("Hi").test {
            val error = awaitError()
            assertTrue(error is WorkerCrashedException)
            assertEquals(BindXError.ERROR_WORKER_CRASHED, (error as WorkerCrashedException).errorCode)
        }
        assertEquals(DaemonConnectionState.CONNECTED, client.connectionState)
        assertEquals(7, client.serviceVersion)

        client.prompt("Again").test {
            assertEquals("ok", awaitItem())
            awaitComplete()
        }
        assertEquals(DaemonConnectionState.CONNECTED, client.connectionState)
    }

    @Test
    fun testInBandWorkerCrashedFailsTurnAndKeepsDaemonConnection() = runTest {
        every {
            mockService.streamInference(any(), any())
        } answers {
            val pipe = org.bindx.core.TokenPipeHelper.createPipe()
            val writer = org.bindx.core.TokenPipeWriter(org.bindx.core.TokenPipeHelper.openOutputStream(pipe[1]))
            Thread {
                writer.writeError(BindXError.ERROR_WORKER_CRASHED, "inference worker died")
                writer.close()
            }.start()
            pipe[0]
        }

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        val req = InferenceRequest(requestId = "r-worker", prompt = "Hi")
        client.streamEvents(req).test {
            assertEquals(InferenceEvent.Error(BindXError.ERROR_WORKER_CRASHED, "inference worker died"), awaitItem())
            val error = awaitError()
            assertTrue(error is WorkerCrashedException)
        }
        assertEquals(DaemonConnectionState.CONNECTED, client.connectionState)
    }

    @Test
    fun testDaemonDeathMarksConnectionDisconnected() = runTest {
        every { mockService.streamInference(any(), any()) } throws DeadObjectException()

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        client.prompt("Hi").test {
            val error = awaitError()
            assertTrue(error is BindXException)
            assertTrue(error !is WorkerCrashedException)
            assertEquals(BindXError.ERROR_SERVICE_TERMINATED, (error as BindXException).errorCode)
        }
        assertEquals(DaemonConnectionState.DISCONNECTED, client.connectionState)
    }

    @Test
    fun testStreamEventsReceivesTokensAndTrailer() = runTest {
        val callbackSlot = slot<IInferenceCallback>()

        every {
            mockService.streamInference(any(), capture(callbackSlot))
        } answers {
            val pipe = org.bindx.core.TokenPipeHelper.createPipe()
            val writer = org.bindx.core.TokenPipeWriter(org.bindx.core.TokenPipeHelper.openOutputStream(pipe[1]))
            Thread {
                callbackSlot.captured.onRoutingDecided("LOCAL_NPU")
                writer.writeChunk("Event token")
                writer.writeComplete(5, 1, 42L, "STOP")
                writer.close()
            }.start()
            pipe[0]
        }

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        val req = InferenceRequest(requestId = "r1", prompt = "Hello")
        client.streamEvents(req).test {
            assertEquals(InferenceEvent.Routing("LOCAL_NPU"), awaitItem())
            assertEquals(InferenceEvent.Token("Event token"), awaitItem())
            assertEquals(InferenceEvent.Complete("STOP", 5, 1, 42L), awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun testStreamEventsForwardsStatusUpdate() = runTest {
        val callbackSlot = slot<IInferenceCallback>()
        val detail = InferenceStatusDetail.encode(
            modality = Modality.TEXT_LLM,
            modelId = "gemma-4-E2B",
        )

        every {
            mockService.streamInference(any(), capture(callbackSlot))
        } answers {
            val pipe = org.bindx.core.TokenPipeHelper.createPipe()
            val writer = org.bindx.core.TokenPipeWriter(org.bindx.core.TokenPipeHelper.openOutputStream(pipe[1]))
            Thread {
                callbackSlot.captured.onStatusUpdate(InferenceStatus.LOADING_WEIGHTS, detail, 15L)
                writer.writeChunk("Hi")
                writer.writeComplete(1, 1, 5L, "STOP")
                writer.close()
            }.start()
            pipe[0]
        }

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        client.streamEvents(InferenceRequest(requestId = "r-status", prompt = "Hi")).test {
            assertEquals(InferenceEvent.StatusUpdate(InferenceStatus.LOADING_WEIGHTS, detail, 15L), awaitItem())
            assertEquals(InferenceEvent.Token("Hi"), awaitItem())
            assertEquals(InferenceEvent.Complete("STOP", 1, 1, 5L), awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun testCancellationTriggersCancelInferenceOnService() = runTest {
        val requestSlot = slot<InferenceRequest>()
        every {
            mockService.streamInference(capture(requestSlot), any())
        } answers {
            val pipe = org.bindx.core.TokenPipeHelper.createPipe()
            pipe[0]
        }

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        client.prompt("Hi").test {
            cancelAndIgnoreRemainingEvents()
        }

        verify { mockService.cancelInference(requestSlot.captured.requestId) }
    }

    @Test
    fun loadSendsNoPromptAndDropsWarmupBytes() = runTest {
        val model = slot<String>()
        val modality = slot<String>()
        val voice = slot<String>()
        every {
            mockService.loadModel(any(), capture(model), capture(modality), capture(voice), any())
        } answers {
            val pipe = org.bindx.core.TokenPipeHelper.createPipe()
            val writer = org.bindx.core.TokenPipeWriter(org.bindx.core.TokenPipeHelper.openOutputStream(pipe[1]))
            Thread {
                writer.writeChunk("Hi.")
                writer.writeComplete(0, 1, 1L, "STOP")
                writer.close()
            }.start()
            pipe[0]
        }

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        client.load("qwen", Modality.TEXT_LLM, voice = "Female (US)").test {
            assertEquals(InferenceEvent.Complete("STOP", 0, 1, 1L), awaitItem())
            awaitComplete()
        }
        assertEquals("qwen", model.captured)
        assertEquals(Modality.TEXT_LLM, modality.captured)
        assertEquals("Female (US)", voice.captured)
        verify(exactly = 0) { mockService.streamInference(any(), any()) }
    }

    @Test
    fun testStreamAudioReceivesTokensAndCompletes() = runTest {
        val callbackSlot = slot<IAudioStreamCallback>()
        val requestSlot = slot<InferenceRequest>()
        val chunk = AudioChunk(pcmData = ByteArray(320), isLast = true, sequenceNumber = 1L)

        every {
            mockService.startAudioStream(capture(requestSlot), capture(callbackSlot))
        } answers {
            org.bindx.core.AudioRingMemoryHelper.createRegion()
        }
        every { mockService.advanceAudioWritePointer(any(), any()) } answers {}

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        client.streamAudio(flowOf(chunk)).test {
            callbackSlot.captured.onReady()
            callbackSlot.captured.onPartialToken("Hello")
            assertEquals("Hello", awaitItem())

            callbackSlot.captured.onPartialToken(" BindX")
            assertEquals(" BindX", awaitItem())

            callbackSlot.captured.onFinalTranscript("Hello BindX")
            awaitComplete()
        }

        verify { mockService.advanceAudioWritePointer(requestSlot.captured.requestId, 320L) }
        verify(atLeast = 1) { mockService.endAudioStream(requestSlot.captured.requestId) }
    }

    @Test
    fun testStreamAudioPropagatesError() = runTest {
        val callbackSlot = slot<IAudioStreamCallback>()
        val chunk = AudioChunk(pcmData = ByteArray(320))

        every {
            mockService.startAudioStream(any(), capture(callbackSlot))
        } answers {
            callbackSlot.captured.onError(500, "STT recognition failure")
            org.bindx.core.AudioRingMemoryHelper.createRegion()
        }

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        client.streamAudio(flowOf(chunk)).test {
            val error = awaitError()
            assertTrue(error is BindXException)
            assertEquals(500, (error as BindXException).errorCode)
        }
    }

    @Test
    fun testStreamAudioEventsEmitsLifecycleEvents() = runTest {
        val callbackSlot = slot<IAudioStreamCallback>()
        val chunk = AudioChunk(pcmData = ByteArray(320))

        every {
            mockService.startAudioStream(any(), capture(callbackSlot))
        } answers {
            org.bindx.core.AudioRingMemoryHelper.createRegion()
        }
        every { mockService.advanceAudioWritePointer(any(), any()) } answers {}

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        client.streamAudioEvents(flowOf(chunk)).test {
            callbackSlot.captured.onStatusUpdate(1, "v=1;modality=STT;modelId=;swapFrom=;swapTo=", 5L)
            assertEquals(
                AudioStreamEvent.StatusUpdate(1, "v=1;modality=STT;modelId=;swapFrom=;swapTo=", 5L),
                awaitItem(),
            )

            callbackSlot.captured.onReady()
            assertEquals(AudioStreamEvent.Ready, awaitItem())

            callbackSlot.captured.onPartialToken("Streaming")
            assertEquals(AudioStreamEvent.PartialToken("Streaming"), awaitItem())

            callbackSlot.captured.onFinalTranscript("Streaming finished")
            assertEquals(AudioStreamEvent.FinalTranscript("Streaming finished"), awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun testStreamAudioCancellationCancelsService() = runTest {
        val requestSlot = slot<InferenceRequest>()
        val chunk = AudioChunk(pcmData = ByteArray(320))

        every {
            mockService.startAudioStream(capture(requestSlot), any())
        } answers {
            org.bindx.core.AudioRingMemoryHelper.createRegion()
        }
        every { mockService.advanceAudioWritePointer(any(), any()) } answers {}

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        client.streamAudio(flowOf(chunk)).test {
            cancelAndIgnoreRemainingEvents()
        }

        verify { mockService.cancelInference(requestSlot.captured.requestId) }
    }

    @Test
    fun testRawPayloadStreamWithOutOfBandAidlCompletion() = runTest {
        val callbackSlot = slot<IInferenceCallback>()
        val expectedStats = org.bindx.core.InferenceStats(
            finishReason = "STOP",
            promptTokens = 10,
            completionTokens = 2,
            durationMs = 250L,
            loadMs = 80L,
            ttftMs = 30L,
            isColdLoad = true,
        )

        every {
            mockService.streamInference(any(), capture(callbackSlot))
        } answers {
            val pipe = org.bindx.core.TokenPipeHelper.createPipe()
            val writer = org.bindx.core.TokenPipeWriter(org.bindx.core.TokenPipeHelper.openOutputStream(pipe[1]))
            Thread {
                // Lane 2: Raw payload bytes without 0x01-0x04 headers
                writer.writeRaw("Pure raw payload ")
                writer.writeRaw("tokens")
                // Native POSIX EOF: close write descriptor
                writer.close()
                // Lane 1 AIDL: Out-of-band completion metrics
                callbackSlot.captured.onComplete(expectedStats)
            }.start()
            pipe[0]
        }

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        val req = InferenceRequest(requestId = "r-raw", prompt = "Hello")
        client.streamEvents(req).test {
            var text = ""
            while (true) {
                val item = awaitItem()
                if (item is InferenceEvent.Token) {
                    text += item.text
                } else if (item is InferenceEvent.Complete) {
                    assertEquals("Pure raw payload tokens", text)
                    assertEquals("STOP", item.finishReason)
                    assertEquals(10, item.promptTokens)
                    assertEquals(2, item.completionTokens)
                    assertEquals(250L, item.durationMs)
                    assertEquals(expectedStats, item.stats)
                    break
                }
            }
            awaitComplete()
        }
    }

    @Test
    fun testRawPayloadPipeEofWithoutAidlCompletionTriggersWorkerCrash() = runTest {
        val callbackSlot = slot<IInferenceCallback>()

        every {
            mockService.streamInference(any(), capture(callbackSlot))
        } answers {
            val pipe = org.bindx.core.TokenPipeHelper.createPipe()
            val writer = org.bindx.core.TokenPipeWriter(org.bindx.core.TokenPipeHelper.openOutputStream(pipe[1]))
            Thread {
                writer.writeRaw("Incomplete generation")
                // Dies abruptly without calling onComplete or onError
                writer.close()
            }.start()
            pipe[0]
        }

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        val req = InferenceRequest(requestId = "r-crash", prompt = "Hello")
        client.streamEvents(req).test {
            val item = awaitItem()
            assertTrue(item is InferenceEvent.Token)
            val errItem = awaitItem()
            assertTrue(errItem is InferenceEvent.Error)
            assertEquals(org.bindx.core.BindXError.ERROR_WORKER_CRASHED, (errItem as InferenceEvent.Error).code)
            val ex = awaitError()
            assertTrue(ex is WorkerCrashedException)
        }
    }

    @Test
    fun testImageTurnDeliversTypedLane1EventsAndEmptyLane2() = runTest {
        val callbackSlot = slot<IInferenceCallback>()
        val progress = org.bindx.core.DiffusionProgress(step = 1, totalSteps = 2, percent = 50, elapsedMillis = 900L)
        val preview = org.bindx.core.DiffusionPreview(
            step = 1,
            totalSteps = 2,
            width = 512,
            height = 512,
            bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01, 0x02),
        )
        val image = org.bindx.core.GeneratedImage(
            filePath = "/hub/generated_images/img_1.png",
            width = 512,
            height = 512,
            byteSize = 4096L,
            appliedParams = org.bindx.core.ImageGenerationParams(steps = 2, cfgScale = 7.5f, seed = 7L),
        )
        val stats = org.bindx.core.InferenceStats(promptTokens = 3, completionTokens = 4, durationMs = 1200L)

        every {
            mockService.streamInference(any(), capture(callbackSlot))
        } answers {
            val pipe = org.bindx.core.TokenPipeHelper.createPipe()
            val writer = org.bindx.core.TokenPipeWriter(org.bindx.core.TokenPipeHelper.openOutputStream(pipe[1]))
            Thread {
                val cb = callbackSlot.captured
                cb.onDiffusionProgress(progress)
                cb.onDiffusionPreview(preview)
                cb.onImageGenerated(image)
                // Image turns write nothing on Lane 2, just POSIX EOF.
                writer.close()
                cb.onComplete(stats)
            }.start()
            pipe[0]
        }

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        val req = InferenceRequest(requestId = "r-img", prompt = "a cat", modality = Modality.TEXT_TO_IMAGE)
        client.streamEvents(req).test {
            assertEquals(InferenceEvent.DiffusionStep(progress), awaitItem())
            val frame = awaitItem()
            assertTrue(frame is InferenceEvent.PreviewFrame)
            assertEquals(preview, (frame as InferenceEvent.PreviewFrame).preview)
            assertEquals(InferenceEvent.ImageReady(image), awaitItem())
            val complete = awaitItem()
            assertTrue(complete is InferenceEvent.Complete)
            assertEquals(stats, (complete as InferenceEvent.Complete).stats)
            awaitComplete()
        }
    }

    @Test
    fun recordSpokeAuditCopiesParentAndBranch() {
        val requestSlot = slot<InferenceRequest>()
        every {
            mockService.recordSpokeAudit(capture(requestSlot), any(), any(), any(), any(), any(), any())
        } answers { }
        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)
        client.recordSpokeAudit(
            prompt = "hello",
            responseText = "world",
            sessionId = "s1",
            parentSessionId = "parent",
            branchId = "branch",
        )
        assertEquals("s1", requestSlot.captured.sessionId)
        assertEquals("parent", requestSlot.captured.parentSessionId)
        assertEquals("branch", requestSlot.captured.branchId)
    }

    @Test
    fun newSessionIdReturnsAUuid() {
        val id = BindXClient.newSessionId()
        assertEquals(id, java.util.UUID.fromString(id).toString())
        assertNotEquals(id, BindXClient.newSessionId())
    }

    @Test
    fun getAvailableModelsParsesCloudAndProviderMetadata() {
        every { mockService.getAvailableModelsJson(Modality.TEXT_LLM) } returns """
            [
                {
                    "id": "gpt-4o",
                    "displayName": "GPT-4o",
                    "modality": "TEXT_LLM",
                    "tier": "LARGE",
                    "sizeBytes": 0,
                    "isResident": false,
                    "contextWindow": 128000,
                    "format": "API",
                    "isCloud": true,
                    "providerName": "OpenAI",
                    "isAvailable": false,
                    "classificationError": "Connection timeout"
                },
                {
                    "id": "local-llama",
                    "displayName": "Llama 3.2 1B",
                    "modality": "TEXT_LLM",
                    "tier": "SMALL",
                    "sizeBytes": 1234567,
                    "isResident": true,
                    "contextWindow": 4096,
                    "format": "GGUF",
                    "isCloud": false
                }
            ]
        """.trimIndent()

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)
        val models = client.getAvailableModels(Modality.TEXT_LLM)

        assertEquals(2, models.size)
        val cloud = models[0]
        assertEquals("gpt-4o", cloud.id)
        assertTrue(cloud.isCloud)
        assertEquals("OpenAI", cloud.providerName)
        assertEquals("API", cloud.format)
        assertEquals(128000, cloud.contextWindow)
        assertEquals(false, cloud.isAvailable)
        assertEquals("Connection timeout", cloud.classificationError)

        val local = models[1]
        assertEquals("local-llama", local.id)
        org.junit.Assert.assertFalse(local.isCloud)
        assertEquals("", local.providerName)
        assertEquals("GGUF", local.format)
        assertEquals(0, local.loadedContextWindow)
        org.junit.Assert.assertFalse(local.growContext)
    }

    @Test
    fun getAvailableModelsParsesLoadedContextAndGrowFlagsWhenPresent() {
        every { mockService.getAvailableModelsJson(Modality.TEXT_LLM) } returns """
            [
                {
                    "id": "gemma-4",
                    "displayName": "Gemma 4",
                    "modality": "TEXT_LLM",
                    "tier": "SMALL",
                    "sizeBytes": 2000000,
                    "isResident": true,
                    "contextWindow": 8192,
                    "loadedContextWindow": 2048,
                    "growContext": true
                }
            ]
        """.trimIndent()

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)
        val models = client.getAvailableModels(Modality.TEXT_LLM)

        assertEquals(1, models.size)
        assertEquals(8192, models[0].contextWindow)
        assertEquals(2048, models[0].loadedContextWindow)
        assertTrue(models[0].growContext)
    }

    @Test
    fun parseAndRoundTripModelContextTuningViaClient() = runTest {
        org.junit.Assert.assertNull(parseModelContextTuning(""))
        org.junit.Assert.assertNull(parseModelContextTuning("{bad"))
        org.junit.Assert.assertNull(parseModelContextTuning("""{"displayName":"NoId"}"""))

        val json = """
            {
                "modelId": "qwen-2.5",
                "displayName": "Qwen 2.5",
                "modality": "TEXT_LLM",
                "isCloud": false,
                "supportsContextControl": true,
                "supportsGrow": true,
                "savedContextTokens": 8192,
                "loadedContextTokens": 2048,
                "maxAnswerTokens": 1024,
                "growToCeiling": true,
                "sliderMin": 512,
                "sliderStep": 512,
                "sliderMax": 32768,
                "typedMin": 512,
                "typedMax": 32768,
                "recommendedContext": 4096,
                "recommendedSource": "Measured",
                "weightBytes": 1500000000,
                "accelerator": "GPU",
                "hasProjector": false,
                "cachedBinaryBytes": 64000000,
                "moeCacheBytes": 2147483648,
                "availRamBytes": 3000000000,
                "totalRamBytes": 8000000000,
                "lowMemory": false,
                "memoryMeasured": true,
                "lmkdRejected": 16384,
                "lmkdLoaded": 8192
            }
        """.trimIndent()

        val parsed = parseModelContextTuning(json)!!
        assertEquals("qwen-2.5", parsed.modelId)
        assertEquals("Qwen 2.5", parsed.displayName)
        assertEquals(8192, parsed.savedContextTokens)
        assertEquals(2048, parsed.loadedContextTokens)
        assertEquals(1024, parsed.maxAnswerTokens)
        assertTrue(parsed.growToCeiling)
        assertEquals(32768, parsed.sliderMax)
        assertEquals(4096, parsed.recommendedContext)
        assertEquals("Measured", parsed.recommendedSource)
        assertEquals(1500000000L, parsed.weightBytes)
        assertEquals("GPU", parsed.accelerator)
        assertEquals(64000000L, parsed.cachedBinaryBytes)
        assertEquals(2147483648L, parsed.moeCacheBytes)
        assertEquals(3000000000L, parsed.availRamBytes)
        assertEquals(8000000000L, parsed.totalRamBytes)
        assertTrue(parsed.memoryMeasured)
        assertEquals(16384, parsed.lmkdRejected)
        assertEquals(8192, parsed.lmkdLoaded)

        every { mockService.getModelContextTuningJson("qwen-2.5") } returns json
        every { mockService.setModelContextTuning("qwen-2.5", 4096, false) } returns """
            {
                "modelId": "qwen-2.5",
                "displayName": "Qwen 2.5",
                "modality": "TEXT_LLM",
                "supportsContextControl": true,
                "supportsGrow": true,
                "savedContextTokens": 4096,
                "loadedContextTokens": 2048,
                "growToCeiling": false
            }
        """.trimIndent()

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        assertEquals(parsed, client.getModelContextTuning("qwen-2.5"))
        val updated = client.setModelContextTuning("qwen-2.5", 4096, false)!!
        assertEquals(4096, updated.savedContextTokens)
        assertEquals(0L, updated.moeCacheBytes)
        org.junit.Assert.assertFalse(updated.growToCeiling)
    }

    @Test
    fun testResolveModelDelegatesToService() {
        val constraint = org.bindx.core.ModelConstraint(
            modality = Modality.TEXT_LLM,
            minTier = org.bindx.core.ModelTier.MEDIUM,
            testedModelIds = listOf("gemma-4-E2B-it"),
        )
        val expected = org.bindx.core.ModelAssigned(
            match = org.bindx.core.ModelMatch.EXACT,
            modelId = "gemma-4-E2B-it",
            displayName = "Gemma 4 E2B",
            family = "gemma4",
            tier = org.bindx.core.ModelTier.MEDIUM,
            contextWindow = 8192,
        )
        every { mockService.resolveModel(constraint) } returns expected

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        assertEquals(expected, client.resolveModel(constraint))
        verify(exactly = 1) { mockService.resolveModel(constraint) }
    }

    @Test
    fun `ensureReady returns Ready when all recipe groups are satisfied`() {
        val recipe = org.bindx.core.AiRecipe(
            callingAppName = "Spoke Chat",
            groups = listOf(
                org.bindx.core.AiRecipeGroup(
                    groupId = "chat",
                    requiredModality = Modality.TEXT_LLM,
                    testedModelIds = listOf("gemma-4-E2B-it"),
                    purpose = "Chat",
                ),
            ),
        )
        val resolution = org.bindx.core.RecipeResolution(
            groups = listOf(
                org.bindx.core.RecipeGroupResolution(
                    groupId = "chat",
                    requiredModality = Modality.TEXT_LLM,
                    satisfied = true,
                    assigned = org.bindx.core.ModelAssigned(
                        match = org.bindx.core.ModelMatch.EXACT,
                        modelId = "gemma-4-E2B-it",
                        displayName = "Gemma 4 E2B",
                    ),
                ),
            ),
        )
        every { mockService.registerRecipe(recipe) } returns resolution

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        val result = client.ensureReady(recipe)
        assertTrue(result is EnsureReadyResult.Ready)
        assertEquals(resolution, (result as EnsureReadyResult.Ready).resolution)
    }

    @Test
    fun `ensureReady returns Degraded with unmet groups when any group is unsatisfied`() {
        val unmetGroup = org.bindx.core.AiRecipeGroup(
            groupId = "stt",
            requiredModality = Modality.STT,
            purpose = "Voice dictation",
        )
        val recipe = org.bindx.core.AiRecipe(
            callingAppName = "Spoke Chat",
            groups = listOf(
                org.bindx.core.AiRecipeGroup(groupId = "chat", requiredModality = Modality.TEXT_LLM),
                unmetGroup,
            ),
        )
        val resolution = org.bindx.core.RecipeResolution(
            groups = listOf(
                org.bindx.core.RecipeGroupResolution("chat", Modality.TEXT_LLM, satisfied = true),
                org.bindx.core.RecipeGroupResolution("stt", Modality.STT, satisfied = false),
            ),
        )
        every { mockService.registerRecipe(recipe) } returns resolution

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        val result = client.ensureReady(recipe)
        assertTrue(result is EnsureReadyResult.Degraded)
        assertEquals(listOf(unmetGroup), (result as EnsureReadyResult.Degraded).unmetGroups)
    }

    @Test
    fun `buildRuntimeInstallIntent builds intent when mockPlayStorePackage is set`() {
        val recipe = org.bindx.core.AiRecipe(
            callingAppName = "Spoke Chat",
            groups = listOf(org.bindx.core.AiRecipeGroup(groupId = "chat", requiredModality = Modality.TEXT_LLM)),
        )
        val prev = BindXClient.mockPlayStorePackage
        try {
            BindXClient.mockPlayStorePackage = "org.bindx.mockstore"
            val intent = BindXClient.buildRuntimeInstallIntent(recipe)
            org.junit.Assert.assertNotNull(intent)
            assertEquals("org.bindx.mockstore", BindXClient.mockPlayStorePackage)
        } finally {
            BindXClient.mockPlayStorePackage = prev
        }
    }

    @Test
    fun testStreamEventsEmitsModelAssignedEvent() = runTest {
        val callbackSlot = slot<IInferenceCallback>()
        val assigned = org.bindx.core.ModelAssigned(
            match = org.bindx.core.ModelMatch.FALLBACK,
            modelId = "qwen2.5-0.5b",
            displayName = "Qwen 2.5 0.5B",
            family = "qwen2",
            tier = org.bindx.core.ModelTier.NANO,
            contextWindow = 4096,
        )

        every {
            mockService.streamInference(any(), capture(callbackSlot))
        } answers {
            val pipe = org.bindx.core.TokenPipeHelper.createPipe()
            val writer = org.bindx.core.TokenPipeWriter(org.bindx.core.TokenPipeHelper.openOutputStream(pipe[1]))
            Thread {
                callbackSlot.captured.onModelAssigned(assigned)
                writer.writeChunk("Hi")
                writer.writeComplete("STOP".length, 1, 50L, "STOP")
                writer.close()
            }.start()
            pipe[0]
        }

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        val request = InferenceRequest(
            requestId = "req-assign-1",
            prompt = "Hello",
            modelConstraint = org.bindx.core.ModelConstraint(minTier = org.bindx.core.ModelTier.MEDIUM),
        )

        client.streamEvents(request).test {
            val first = awaitItem()
            assertTrue(first is InferenceEvent.ModelAssigned)
            assertEquals(assigned, (first as InferenceEvent.ModelAssigned).assigned)
            assertEquals(InferenceEvent.Token("Hi"), awaitItem())
            val complete = awaitItem()
            assertTrue(complete is InferenceEvent.Complete)
            awaitComplete()
        }
    }
}
