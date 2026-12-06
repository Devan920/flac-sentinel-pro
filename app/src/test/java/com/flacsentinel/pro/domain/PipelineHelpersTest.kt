package com.flacsentinel.pro.domain

import android.media.AudioFormat
import com.flacsentinel.pro.core.model.RepeatMode
import com.flacsentinel.pro.core.model.UserSettingsState
import com.flacsentinel.pro.data.repository.SafLibraryRepository
import com.flacsentinel.pro.service.BitPerfectAudioRouter
import com.flacsentinel.pro.service.SentinelPlaybackCoordinator
import com.flacsentinel.pro.service.UsbAudioDescriptorParser
import com.flacsentinel.pro.ui.player.detectSourceCodecLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PipelineHelpersTest {

    @Test
    fun `buildSanitizedFtsQuery strips unsafe FTS5 operators cleanly`() {
        assertEquals(
            "\"Pink\"* \"Floyd\"* \"24\"* \"96\"* \"Dark\"*",
            SafLibraryRepository.buildSanitizedFtsQuery("Pink Floyd - (24/96) \"Dark\"")
        )
        assertEquals("", SafLibraryRepository.buildSanitizedFtsQuery("   --- () : * "))
    }

    @Test
    fun `parseFlacStreamInfo decodes 24bit 192kHz header and MD5 from ranged bytes`() {
        // Construct minimal valid fLaC + STREAMINFO (last block = 1, type = 0, len = 34)
        val bytes = ByteArray(42)
        bytes[0] = 'f'.code.toByte()
        bytes[1] = 'L'.code.toByte()
        bytes[2] = 'a'.code.toByte()
        bytes[3] = 'C'.code.toByte()
        bytes[4] = 0x80.toByte() // last=1, type=0 (STREAMINFO)
        bytes[5] = 0x00
        bytes[6] = 0x00
        bytes[7] = 34.toByte()

        // STREAMINFO starts at index 8; packed 64 bits at index 8 + 10 = 18..25:
        // sampleRate = 192000 (0x2EE00), channels = 2 (stored 1), bitDepth = 24 (stored 23), totalSamples = 1920000
        val packed = (192000L shl 44) or
            (1L shl 41) or
            (23L shl 36) or
            1_920_000L
        for (i in 0 until 8) {
            bytes[18 + i] = ((packed ushr ((7 - i) * 8)) and 0xFFL).toByte()
        }
        // MD5 at bytes 26..41
        for (i in 0 until 16) {
            bytes[26 + i] = (i + 1).toByte()
        }

        val info = RemoteLibraryManager.parseFlacStreamInfo(bytes)
        assertNotNull(info)
        assertEquals(192000, info!!.sampleRate)
        assertEquals(2, info.channels)
        assertEquals(24, info.bitDepth)
        assertEquals(1_920_000L, info.totalSamples)
        assertEquals("0102030405060708090a0b0c0d0e0f10", info.streaminfoMd5Hex)
        assertFalse(info.allZeroMd5)

        assertNull(RemoteLibraryManager.parseFlacStreamInfo(byteArrayOf(1, 2, 3, 4)))
    }

    @Test
    fun `selectBestBitPerfectCandidate prefers exact rate and aligned 32-bit or Float format`() {
        val candidates = listOf(
            BitPerfectAudioRouter.MixerCandidate(
                index = 0,
                sampleRate = 48000,
                encoding = AudioFormat.ENCODING_PCM_16BIT,
                channelMask = AudioFormat.CHANNEL_OUT_STEREO,
                isBitPerfect = true
            ),
            BitPerfectAudioRouter.MixerCandidate(
                index = 1,
                sampleRate = 48000,
                encoding = AudioFormat.ENCODING_PCM_24BIT_PACKED,
                channelMask = AudioFormat.CHANNEL_OUT_STEREO,
                isBitPerfect = true
            ),
            BitPerfectAudioRouter.MixerCandidate(
                index = 2,
                sampleRate = 48000,
                encoding = AudioFormat.ENCODING_PCM_32BIT,
                channelMask = AudioFormat.CHANNEL_OUT_STEREO,
                isBitPerfect = true
            ),
            BitPerfectAudioRouter.MixerCandidate(
                index = 3,
                sampleRate = 96000,
                encoding = AudioFormat.ENCODING_PCM_FLOAT,
                channelMask = AudioFormat.CHANNEL_OUT_STEREO,
                isBitPerfect = false
            )
        )

        val picked24_48 = BitPerfectAudioRouter.selectBestBitPerfectCandidate(
            candidates = candidates,
            targetSampleRate = 48000,
            targetBitDepth = 24
        )
        assertNotNull(picked24_48)
        assertEquals(2, picked24_48!!.index)
        assertEquals(AudioFormat.ENCODING_PCM_32BIT, picked24_48.encoding)
        assertEquals(3, BitPerfectAudioRouter.toNativeOboeFormatHint(picked24_48.encoding))

        val packedVsFloat = BitPerfectAudioRouter.selectBestBitPerfectCandidate(
            candidates = listOf(
                BitPerfectAudioRouter.MixerCandidate(
                    index = 0,
                    sampleRate = 48000,
                    encoding = AudioFormat.ENCODING_PCM_FLOAT,
                    channelMask = AudioFormat.CHANNEL_OUT_STEREO,
                    isBitPerfect = true
                ),
                BitPerfectAudioRouter.MixerCandidate(
                    index = 1,
                    sampleRate = 48000,
                    encoding = AudioFormat.ENCODING_PCM_24BIT_PACKED,
                    channelMask = AudioFormat.CHANNEL_OUT_STEREO,
                    isBitPerfect = true
                )
            ),
            targetSampleRate = 48000,
            targetBitDepth = 24
        )
        assertNotNull(packedVsFloat)
        assertEquals(1, packedVsFloat!!.index)
        assertEquals(AudioFormat.ENCODING_PCM_24BIT_PACKED, packedVsFloat.encoding)
        assertEquals(2, BitPerfectAudioRouter.toNativeOboeFormatHint(packedVsFloat.encoding))

        val picked16_48 = BitPerfectAudioRouter.selectBestBitPerfectCandidate(
            candidates = candidates,
            targetSampleRate = 48000,
            targetBitDepth = 16
        )
        assertNotNull(picked16_48)
        assertEquals(0, picked16_48!!.index)
        assertEquals(1, BitPerfectAudioRouter.toNativeOboeFormatHint(picked16_48.encoding))
    }

    @Test
    fun `isSupportedAudioFile accepts FLAC WAV WAVE AIFF AIF extensions and MIME types`() {
        assertTrue(SafLibraryRepository.isSupportedAudioFile("01 Track.flac", ""))
        assertTrue(SafLibraryRepository.isSupportedAudioFile("02 Master.WAV", ""))
        assertTrue(SafLibraryRepository.isSupportedAudioFile("03 Tape.wave", ""))
        assertTrue(SafLibraryRepository.isSupportedAudioFile("04 Studio.AIFF", ""))
        assertTrue(SafLibraryRepository.isSupportedAudioFile("05 Archive.aif", ""))

        assertTrue(SafLibraryRepository.isSupportedAudioFile("unknown", "audio/flac"))
        assertTrue(SafLibraryRepository.isSupportedAudioFile("unknown", "audio/x-flac"))
        assertTrue(SafLibraryRepository.isSupportedAudioFile("unknown", "application/x-flac"))
        assertTrue(SafLibraryRepository.isSupportedAudioFile("unknown", "audio/wav"))
        assertTrue(SafLibraryRepository.isSupportedAudioFile("unknown", "audio/x-wav"))
        assertTrue(SafLibraryRepository.isSupportedAudioFile("unknown", "audio/wave"))
        assertTrue(SafLibraryRepository.isSupportedAudioFile("unknown", "audio/vnd.wave"))
        assertTrue(SafLibraryRepository.isSupportedAudioFile("unknown", "audio/aiff"))
        assertTrue(SafLibraryRepository.isSupportedAudioFile("unknown", "audio/x-aiff"))

        assertFalse(SafLibraryRepository.isSupportedAudioFile("06 Compressed.mp3", "audio/mpeg"))
        assertFalse(SafLibraryRepository.isSupportedAudioFile("cover.jpg", "image/jpeg"))
        assertFalse(SafLibraryRepository.isSupportedAudioFile("album.cue", "application/octet-stream"))
    }

    @Test
    fun `detectSourceCodecLabel identifies WAV AIFF and FLAC from filename or URI`() {
        assertEquals("WAV", detectSourceCodecLabel("24_48_Master.WAV"))
        assertEquals("WAV", detectSourceCodecLabel("track.wave"))
        assertEquals("AIFF", detectSourceCodecLabel("Vinyl_Rip.aif"))
        assertEquals("AIFF", detectSourceCodecLabel(null, "content://tree/doc/Audio%20Test.AIFF?param=1"))
        assertEquals("FLAC", detectSourceCodecLabel("track.flac"))
    }

    @Test
    fun `queue progression respects shuffle and repeat modes and settings defaults`() {
        assertEquals(
            2,
            SentinelPlaybackCoordinator.resolveNextQueueIndex(
                queueSize = 5,
                currentIndex = 1,
                shuffleEnabled = false,
                repeatMode = RepeatMode.OFF,
                isNaturalCompletion = false
            )
        )
        assertEquals(
            -1,
            SentinelPlaybackCoordinator.resolveNextQueueIndex(
                queueSize = 5,
                currentIndex = 4,
                shuffleEnabled = false,
                repeatMode = RepeatMode.OFF,
                isNaturalCompletion = true
            )
        )
        assertEquals(
            0,
            SentinelPlaybackCoordinator.resolveNextQueueIndex(
                queueSize = 5,
                currentIndex = 4,
                shuffleEnabled = false,
                repeatMode = RepeatMode.ALL,
                isNaturalCompletion = true
            )
        )
        assertEquals(
            3,
            SentinelPlaybackCoordinator.resolveNextQueueIndex(
                queueSize = 5,
                currentIndex = 3,
                shuffleEnabled = false,
                repeatMode = RepeatMode.ONE,
                isNaturalCompletion = true
            )
        )
        // Shuffle avoids repeating current index 2 when pick == 2 -> bumps to 3
        assertEquals(
            3,
            SentinelPlaybackCoordinator.resolveNextQueueIndex(
                queueSize = 5,
                currentIndex = 2,
                shuffleEnabled = true,
                repeatMode = RepeatMode.OFF,
                isNaturalCompletion = false,
                randomPick = { 2 }
            )
        )
        assertEquals(
            4,
            SentinelPlaybackCoordinator.resolvePreviousQueueIndex(
                queueSize = 5,
                currentIndex = 0,
                repeatMode = RepeatMode.ALL
            )
        )

        val defaults = UserSettingsState()
        assertFalse(defaults.onboardingCompleted)
        assertEquals(19.5f, defaults.spectralThresholdKhz, 0.001f)
    }

    @Test
    fun `parseRawAudioDescriptors extracts UAC1 discrete sample rates and UAC2 bit depths`() {
        // Synthetic USB Configuration + UAC1 AudioControl + UAC1 AudioStreaming (24-bit @ 44.1k, 96k, 192k) + UAC2 32-bit
        val raw = byteArrayOf(
            // Interface 0: Audio Control (UAC1)
            9, 0x04, 0x00, 0x00, 0x00, 0x01, 0x01, 0x00, 0x00,
            // Interface 1 Alt 1: Audio Streaming (UAC1, 1 EP)
            9, 0x04, 0x01, 0x01, 0x01, 0x01, 0x02, 0x00, 0x00,
            // CS_INTERFACE FORMAT_TYPE_I (length=17, 2ch, 3 bytes slot, 24-bit, 3 discrete rates: 44100, 96000, 192000)
            17, 0x24, 0x02, 0x01, 0x02, 0x03, 24, 0x03,
            0x44, 0xAC.toByte(), 0x00, // 44100 Hz LE
            0x00, 0x77, 0x01,          // 96000 Hz LE
            0x00, 0xEE.toByte(), 0x02, // 192000 Hz LE
            // Interface 2 Alt 1: Audio Streaming (UAC2 protocol=0x20, 1 EP)
            9, 0x04, 0x02, 0x01, 0x01, 0x01, 0x02, 0x20, 0x00,
            // CS_INTERFACE UAC2 AS_FORMAT_TYPE_I (length=6, 4 bytes subslot, 32-bit resolution)
            6, 0x24, 0x02, 0x01, 0x04, 32
        )

        val caps = UsbAudioDescriptorParser.parseRawAudioDescriptors(raw)
        assertTrue(caps.hasAudioControlInterface)
        assertTrue(caps.hasAudioStreamingInterface)
        assertTrue(caps.isUac2)
        assertEquals(listOf(44100, 96000, 192000), caps.supportedSampleRates)
        assertEquals(listOf(24, 32), caps.supportedBitDepths)
    }

    @Test
    fun `parseRawAudioDescriptors ignores non-audio USB interfaces`() {
        val hidOnly = byteArrayOf(
            9, 0x04, 0x00, 0x00, 0x01, 0x03, 0x01, 0x01, 0x00
        )
        val caps = UsbAudioDescriptorParser.parseRawAudioDescriptors(hidOnly)
        assertFalse(caps.hasAudioControlInterface)
        assertFalse(caps.hasAudioStreamingInterface)
        assertTrue(caps.supportedSampleRates.isEmpty())
        assertTrue(caps.supportedBitDepths.isEmpty())
    }
}
