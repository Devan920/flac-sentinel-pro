package com.flacsentinel.pro.domain

import com.flacsentinel.pro.core.model.CueIssueType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class CueParserTest {

    private val sampleCueText = """
        REM GENRE "Progressive Rock"
        REM DATE 1973
        REM DISCID 8B0A120A
        PERFORMER "Pink Floyd"
        TITLE "The Dark Side of the Moon"
        FILE "Dark Side of the Moon.wav" WAVE
          TRACK 01 AUDIO
            TITLE "Speak to Me"
            PERFORMER "Pink Floyd"
            INDEX 01 00:00:00
          TRACK 02 AUDIO
            TITLE "Breathe (In the Air)"
            INDEX 00 01:05:37
            INDEX 01 01:07:00
          TRACK 03 AUDIO
            TITLE "On the Run"
            INDEX 01 03:54:50
    """.trimIndent()

    @Test
    fun `parses UTF-8 and UTF-8 BOM cue sheets accurately`() {
        val plainBytes = sampleCueText.toByteArray(Charsets.UTF_8)
        val parsedPlain = CueParser.parse(plainBytes)

        assertEquals("UTF-8", parsedPlain.encodingDetected)
        assertEquals("Progressive Rock", parsedPlain.genre)
        assertEquals("1973", parsedPlain.date)
        assertEquals("8B0A120A", parsedPlain.discId)
        assertEquals("Pink Floyd", parsedPlain.albumPerformer)
        assertEquals("The Dark Side of the Moon", parsedPlain.albumTitle)
        assertEquals("Dark Side of the Moon.wav", parsedPlain.declaredAudioFile)
        assertEquals(3, parsedPlain.rawTracks.size)
        assertEquals("Breathe (In the Air)", parsedPlain.rawTracks[1].title)

        val bomBytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + plainBytes
        val parsedBom = CueParser.parse(bomBytes)
        assertEquals("UTF-8-BOM", parsedBom.encodingDetected)
        assertEquals(3, parsedBom.rawTracks.size)
        assertEquals("Progressive Rock", parsedBom.genre)
    }

    @Test
    fun `parses UTF-16 LE BOM cue sheet`() {
        val bom = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val body = sampleCueText.toByteArray(Charsets.UTF_16LE)
        val parsed = CueParser.parse(bom + body)

        assertEquals("UTF-16LE", parsed.encodingDetected)
        assertEquals("The Dark Side of the Moon", parsed.albumTitle)
        assertEquals(3, parsed.rawTracks.size)
        assertEquals("On the Run", parsed.rawTracks[2].title)
    }

    @Test
    fun `parses Windows-1252 cue sheet preserving extended Latin characters`() {
        val win1252Cue = """
            REM GENRE "Classical"
            REM DATE 1998
            PERFORMER "René Müller"
            TITLE "Café – Nocturne’s"
            FILE "Cafe.flac" WAVE
              TRACK 01 AUDIO
                TITLE "Prélude"
                INDEX 01 00:00:00
        """.trimIndent()
        val bytes = win1252Cue.toByteArray(Charset.forName("windows-1252"))
        val parsed = CueParser.parse(bytes)

        assertEquals("Windows-1252", parsed.encodingDetected)
        assertEquals("René Müller", parsed.albumPerformer)
        assertEquals("Café – Nocturne’s", parsed.albumTitle)
        assertEquals("Prélude", parsed.rawTracks.single().title)

        val validated = CueParser.validate(
            parsed = parsed,
            sampleRate = 44100,
            totalFlacSamples = 44100L * 120L,
            resolvedFileExists = true,
            resolvedFileName = "Cafe.flac"
        )
        assertEquals(CueIssueType.ENCODING_WARNING, validated.issueType)
        assertTrue(validated.canAutoRepair)
    }

    @Test
    fun `calculates exact MM_SS_FF sample offsets at 44100 and 96000 Hz`() {
        // 01:07:00 = 67 seconds * 75 frames = 5025 frames
        val framesTrack2 = CueParser.parseCueTimestampToFrames("01:07:00")!!
        assertEquals(5025L, framesTrack2)
        assertEquals(67L * 44100L, CueParser.framesToSampleOffset(framesTrack2, 44100))
        assertEquals(67L * 96000L, CueParser.framesToSampleOffset(framesTrack2, 96000))

        // 03:54:50 = (234 * 75) + 50 = 17600 frames
        // At 44100 Hz: 17600 * 588 = 10,348,800 samples
        val framesTrack3 = CueParser.parseCueTimestampToFrames("03:54:50")!!
        assertEquals(17600L, framesTrack3)
        assertEquals(10_348_800L, CueParser.framesToSampleOffset(framesTrack3, 44100))
        // At 96000 Hz: 17600 * 1280 = 22,528,000 samples
        assertEquals(22_528_000L, CueParser.framesToSampleOffset(framesTrack3, 96000))

        // Invalid SS or FF must return null
        assertNull(CueParser.parseCueTimestampToFrames("01:60:00"))
        assertNull(CueParser.parseCueTimestampToFrames("01:10:75"))
        assertNull(CueParser.parseCueTimestampToFrames("01:10"))
    }

    @Test
    fun `validates pregap boundaries, wrong wav extension, and auto-repair output`() {
        val parsed = CueParser.parse(sampleCueText.toByteArray(Charsets.UTF_8))
        val totalSamples = 44100L * 400L

        val validatedBroken = CueParser.validate(
            parsed = parsed,
            sampleRate = 44100,
            totalFlacSamples = totalSamples,
            resolvedFileExists = true,
            resolvedFileName = "Dark Side of the Moon.flac"
        )
        assertEquals(CueIssueType.WRONG_EXTENSION, validatedBroken.issueType)
        assertTrue(validatedBroken.canAutoRepair)

        // Track 1 must end at Track 2 INDEX 00 (01:05:37 -> 4912 frames * 588 = 2,888,256 samples)
        assertEquals(0L, validatedBroken.tracks[0].startSample)
        assertEquals(4912L * 588L, validatedBroken.tracks[0].endSample)
        assertEquals(67L * 44100L, validatedBroken.tracks[1].startSample)
        assertEquals(totalSamples, validatedBroken.tracks[2].endSample)

        // Auto-repair rewrites FILE "*.wav" -> FILE "*.flac" while preserving metadata & tracks
        val repairedText = CueParser.repairCueText(sampleCueText, "Dark Side of the Moon.flac")
        assertTrue(repairedText.contains("""FILE "Dark Side of the Moon.flac" WAVE"""))
        assertFalse(repairedText.contains(".wav"))

        val reParsed = CueParser.parse(repairedText.toByteArray(Charsets.UTF_8))
        val reValidated = CueParser.validate(
            parsed = reParsed,
            sampleRate = 44100,
            totalFlacSamples = totalSamples,
            resolvedFileExists = true,
            resolvedFileName = "Dark Side of the Moon.flac"
        )
        assertEquals(CueIssueType.NONE, reValidated.issueType)
        assertFalse(reValidated.canAutoRepair)
    }

    @Test
    fun `detects missing file and sample count mismatch`() {
        val parsed = CueParser.parse(sampleCueText.toByteArray(Charsets.UTF_8))

        val missing = CueParser.validate(
            parsed = parsed,
            sampleRate = 44100,
            totalFlacSamples = 0L,
            resolvedFileExists = false,
            resolvedFileName = null
        )
        assertEquals(CueIssueType.MISSING_FILE, missing.issueType)
        assertFalse(missing.canAutoRepair)

        val repairedText = CueParser.repairCueText(sampleCueText, "Dark Side of the Moon.flac")
        val repairedParsed = CueParser.parse(repairedText.toByteArray(Charsets.UTF_8))
        // Shorter FLAC than track 3 start time (03:54:50 = ~234.67s)
        val mismatch = CueParser.validate(
            parsed = repairedParsed,
            sampleRate = 44100,
            totalFlacSamples = 44100L * 180L,
            resolvedFileExists = true,
            resolvedFileName = "Dark Side of the Moon.flac"
        )
        assertEquals(CueIssueType.SAMPLE_COUNT_MISMATCH, mismatch.issueType)
    }
}
