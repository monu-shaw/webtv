package com.webtv.phone

import android.Manifest
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.Bundle
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.webtv.core.ServerAddress
import com.webtv.core.WebTvApi
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhoneShareJourneyTest {
    @Test fun sourceServiceStreamsSelectedFileAndStops() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        val address = arguments.getString("testServer").orEmpty()
        assumeTrue("Supply an isolated testServer", address.isNotEmpty())
        val api = WebTvApi(ServerAddress.normalize(address))
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= 33)
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val file = File(context.cacheDir, "sharing-tests/Phone sharing test.mp4")
        file.parentFile!!.mkdirs()
        makeSilentVideo(file)
        val uri = FileProvider.getUriForFile(context, "com.webtv.phone.testfiles", file)
        ActivityScenario.launch(MainActivity::class.java).use {
            try {
                instrumentation.runOnMainSync { PhoneShareService.start(context, api.server, uri) }
                var id = ""
                withTimeout(30_000) {
                    while (id.isEmpty()) {
                        assertFalse(PhoneSharing.state.value.message, PhoneSharing.state.value.error)
                        id = api.phoneShares().firstOrNull { video -> video.name == file.name }?.id.orEmpty()
                        if (id.isEmpty()) delay(200)
                    }
                }
                val video = api.phoneShares().first { item -> item.id == id }
                val head = WebTvApi.http.newCall(Request.Builder().url(api.stream(video)).head().build()).execute()
                head.use { response -> assertEquals(200, response.code); assertEquals(file.length().toString(), response.header("Content-Length")) }
                val offset = (file.length() - 101).coerceAtLeast(0)
                val response = WebTvApi.http.newCall(Request.Builder().url(api.stream(video)).header("Range", "bytes=$offset-").build()).execute()
                response.use {
                    assertEquals(206, it.code)
                    val expected = ByteArray((file.length() - offset).toInt())
                    RandomAccessFile(file, "r").use { original -> original.seek(offset); original.readFully(expected) }
                    assertArrayEquals(expected, it.body!!.bytes())
                }
                api.saveProgress(id, 3.0, false)
                assertEquals(3.0, api.phoneShares().first { item -> item.id == id }.position, 0.0)
                instrumentation.sendStatus(2, Bundle().apply { putString("stream", "PHONE_SOURCE_READY:$id\n") })
                if (arguments.getString("waitForTv") == "true") {
                    withTimeout(150_000) {
                        while (api.phoneShares().firstOrNull { item -> item.id == id }?.completed != true) delay(500)
                    }
                }
                instrumentation.runOnMainSync { PhoneShareService.stop(context) }
                withTimeout(10_000) { while (api.phoneShares().any { item -> item.id == id }) delay(200) }
                assertFalse(PhoneSharing.state.value.active)
            } finally {
                instrumentation.runOnMainSync { PhoneShareService.stop(context) }
                file.delete()
            }
        }
    }

    /** Original silent test footage; never reads the user's gallery or changes their watch history. */
    private fun makeSilentVideo(file: File) {
        val width = 320; val height = 240; val frames = 450; val fps = 15
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 180000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxing = false
        var track = -1
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            val pixels = ByteArray(width * height * 3 / 2) { 128.toByte() }
            var frame = 0
            var inputDone = false
            var outputDone = false
            val deadline = System.currentTimeMillis() + 60000
            while (!outputDone) {
                check(System.currentTimeMillis() < deadline) { "Test video encoder timed out" }
                if (!inputDone) {
                    val input = codec.dequeueInputBuffer(10000)
                    if (input >= 0) {
                        if (frame == frames) {
                            codec.queueInputBuffer(input, 0, 0, frame * 1_000_000L / fps, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            java.util.Arrays.fill(pixels, 0, width * height, (32 + frame % 180).toByte())
                            codec.getInputBuffer(input)!!.apply { clear(); put(pixels) }
                            codec.queueInputBuffer(input, 0, pixels.size, frame * 1_000_000L / fps, 0)
                            frame++
                        }
                    }
                }
                val output = codec.dequeueOutputBuffer(info, 10000)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.outputFormat); muxer.start(); muxing = true
                } else if (output >= 0) {
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        check(muxing)
                        muxer.writeSampleData(track, codec.getOutputBuffer(output)!!, info)
                    }
                    outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(output, false)
                }
            }
        } finally {
            runCatching { codec.stop() }; codec.release()
            if (muxing) muxer.stop()
            muxer.release()
        }
    }
}
