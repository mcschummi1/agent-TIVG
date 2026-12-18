package com.sebialex.agent

import com.sebialex.agent.data.llm.VideoModels
import com.sebialex.agent.data.llm.VideoModelRef
import com.sebialex.agent.data.llm.VideoOptions
import com.sebialex.agent.data.local.DeviceInfo
import com.sebialex.agent.data.local.LocalVideoModels
import com.sebialex.agent.domain.model.ToolCall
import com.sebialex.agent.data.llm.OpenRouterBrain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests for video generation: tool call parsing, model catalog, and device detection. */
class VideoGenerationTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test fun generateVideoParsesAllFields() {
        val call = OpenRouterBrain.parseToolCall(
            "1", "generate_video",
            """{
                "prompt":"a sunset over the ocean",
                "filename":"videos/sunset.mp4",
                "aspect_ratio":"16:9",
                "seconds":5,
                "resolution":"720p",
                "negative_prompt":"blurry, low quality",
                "fps":24,
                "seed":12345,
                "audio":true,
                "start_image":"images/start.png",
                "end_image":"images/end.png"
            }""",
        ) as ToolCall.GenerateVideo
        assertEquals("a sunset over the ocean", call.prompt)
        assertEquals("videos/sunset.mp4", call.filename)
        assertEquals("16:9", call.aspectRatio)
        assertEquals(5, call.seconds)
        assertEquals("720p", call.resolution)
        assertEquals("blurry, low quality", call.negativePrompt)
        assertEquals(24, call.fps)
        assertEquals(12345L, call.seed)
        assertEquals(true, call.audio)
        assertEquals("images/start.png", call.startImage)
        assertEquals("images/end.png", call.endImage)
    }

    @Test fun generateVideoParsesMinimalFields() {
        val call = OpenRouterBrain.parseToolCall(
            "1", "generate_video", """{"prompt":"a cat"}""",
        ) as ToolCall.GenerateVideo
        assertEquals("a cat", call.prompt)
        assertNull(call.filename)
        assertNull(call.aspectRatio)
        assertNull(call.seconds)
        assertNull(call.resolution)
        assertNull(call.negativePrompt)
        assertNull(call.fps)
        assertNull(call.seed)
        assertNull(call.audio)
        assertNull(call.startImage)
        assertNull(call.endImage)
    }

    @Test fun generateVideoClampsSecondsAndFps() {
        val call = OpenRouterBrain.parseToolCall(
            "1", "generate_video", """{"prompt":"x","seconds":999,"fps":999}""",
        ) as ToolCall.GenerateVideo
        assertNull(call.seconds) // out of 1..60 range
        assertNull(call.fps) // out of 1..60 range
    }

    @Test fun generateVideoMissingPromptIsInvalid() {
        val call = OpenRouterBrain.parseToolCall("1", "generate_video", "{}")
        assertTrue(call is ToolCall.Invalid)
    }

    @Test fun videoOptionsCarriesAllFields() {
        val opts = VideoOptions(
            aspectRatio = "9:16",
            seconds = 5,
            resolution = "480p",
            negativePrompt = "blurry",
            fps = 30,
            seed = 42L,
            audio = false,
            startImage = "start.png",
            endImage = "end.png",
        )
        assertEquals("9:16", opts.aspectRatio)
        assertEquals(5, opts.seconds)
        assertEquals("480p", opts.resolution)
        assertEquals("blurry", opts.negativePrompt)
        assertEquals(30, opts.fps)
        assertEquals(42L, opts.seed)
        assertEquals(false, opts.audio)
        assertEquals("start.png", opts.startImage)
        assertEquals("end.png", opts.endImage)
    }

    @Test fun videoModelsCatalogHasAllProviders() {
        assertTrue(VideoModels.agnesModels().isNotEmpty())
        assertTrue(VideoModels.pollinationsModels().isNotEmpty())
        assertTrue(VideoModels.magicHourModels().isNotEmpty())
        assertTrue(VideoModels.deviceModels().isNotEmpty())
    }

    @Test fun agnesModelHasCorrectRef() {
        val agnes = VideoModels.agnesModels().first()
        assertEquals(VideoModels.PROVIDER_AGNES, agnes.ref.provider)
        assertEquals(VideoModels.AGNES_MODEL, agnes.ref.model)
    }

    @Test fun deviceModelsComeFromLocalCatalog() {
        val device = VideoModels.deviceModels()
        assertEquals(LocalVideoModels.all.size, device.size)
        assertTrue(device.all { it.ref.provider == VideoModels.PROVIDER_DEVICE })
    }

    @Test fun localVideoModelsResolve() {
        val model = LocalVideoModels.resolve("local/video/ltx-video-2b-q4")
        assertTrue(model != null)
        assertEquals("LTX-Video 2B Distilled (Q4_0)", model!!.name)
        assertEquals(6, model.minRamGb)
    }

    @Test fun localVideoModelsDisplayName() {
        assertEquals(
            "LTX-Video 2B Distilled (Q4_0)",
            LocalVideoModels.displayName("local/video/ltx-video-2b-q4"),
        )
        assertEquals("unknown", LocalVideoModels.displayName("unknown"))
    }

    @Test fun videoModelRefEquality() {
        val a = VideoModelRef(VideoModels.PROVIDER_AGNES, "model1")
        val b = VideoModelRef(VideoModels.PROVIDER_AGNES, "model1")
        val c = VideoModelRef(VideoModels.PROVIDER_OPENROUTER, "model1")
        assertEquals(a, b)
        assertTrue(a != c)
    }

    @Test fun deviceInfoDetectsFamily() {
        // DeviceInfo.family() reads Build properties; in unit tests these are null/empty.
        // We just verify it doesn't crash and returns a valid enum.
        val family = DeviceInfo.family()
        assertTrue(family != null)
    }

    @Test fun videoModelsDefaultIsPollinations() {
        assertEquals(VideoModels.PROVIDER_POLLINATIONS, VideoModels.DEFAULT.provider)
    }

    @Test fun parseOpenRouterVideoModelsFiltersVideoOnly() {
        val body = """
            {"data":[
                {"id":"model/video-1","name":"Video Model 1","architecture":{"output_modalities":["video"]}},
                {"id":"model/text-1","name":"Text Model 1","architecture":{"output_modalities":["text"]}},
                {"id":"model/both-1","name":"Both Model 1","architecture":{"output_modalities":["text","video"]}}
            ]}
        """.trimIndent()
        val models = VideoModels.parseOpenRouterVideoModels(body)
        assertEquals(2, models.size)
        assertTrue(models.any { it.ref.model == "model/video-1" })
        assertTrue(models.any { it.ref.model == "model/both-1" })
        assertFalse(models.any { it.ref.model == "model/text-1" })
    }
}
