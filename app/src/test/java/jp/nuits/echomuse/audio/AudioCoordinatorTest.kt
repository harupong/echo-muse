package jp.nuits.echomuse.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioCoordinatorTest {

    private class FakeMediaController(override var isPlaying: Boolean = false) : MediaPlaybackController {
        var pauseCalls = 0
        var resumeCalls = 0
        var ducked = false
        val duckHistory = mutableListOf<Boolean>()

        override fun pauseForInterruption() {
            pauseCalls += 1
            isPlaying = false
        }

        override fun resumeAfterInterruption() {
            resumeCalls += 1
            isPlaying = true
        }

        override fun duck(ducked: Boolean) {
            this.ducked = ducked
            duckHistory.add(ducked)
        }
    }

    @Test
    fun alertPausesPlayingMediaAndResumesAfterStopping() {
        val coord = AudioCoordinator()
        val media = FakeMediaController(isPlaying = true)
        coord.registerMediaController(media)

        coord.onAlertRingingStarted()
        assertTrue(coord.isAlertRinging())
        assertEquals(1, media.pauseCalls)
        assertFalse(media.isPlaying)

        coord.onAlertRingingStopped()
        assertFalse(coord.isAlertRinging())
        assertEquals(1, media.resumeCalls)
        assertTrue(media.isPlaying)
    }

    @Test
    fun idleMediaIsNeverAutoResumedAfterCallOrAlert() {
        val coord = AudioCoordinator()
        val media = FakeMediaController(isPlaying = false)
        coord.registerMediaController(media)

        coord.onCallStarted()
        coord.onCallEnded()
        coord.onAlertRingingStarted()
        coord.onAlertRingingStopped()

        assertEquals(0, media.pauseCalls)
        assertEquals(0, media.resumeCalls)
        assertFalse(media.isPlaying)
    }

    @Test
    fun mediaResumesOnlyAfterBothCallAndAlertEnd() {
        val coord = AudioCoordinator()
        val media = FakeMediaController(isPlaying = true)
        coord.registerMediaController(media)

        coord.onCallStarted()
        assertEquals(1, media.pauseCalls)

        coord.onAlertRingingStarted()
        assertEquals(1, media.pauseCalls)

        coord.onCallEnded()
        assertEquals(0, media.resumeCalls)

        coord.onAlertRingingStopped()
        assertEquals(1, media.resumeCalls)
        assertTrue(media.isPlaying)
    }

    @Test
    fun explicitMediaChangeDuringCallCancelsStaleAutoResume() {
        val coord = AudioCoordinator()
        val media = FakeMediaController(isPlaying = true)
        coord.registerMediaController(media)

        coord.onCallStarted()
        assertEquals(1, media.pauseCalls)

        // User asked Muse to stop music during the call.
        coord.notifyMediaStateChanged()
        coord.onCallEnded()

        assertEquals(0, media.resumeCalls)
        assertFalse(media.isPlaying)
    }

    @Test
    fun registeringPlayingMediaDuringActiveCallOrAlertImmediatelyPausesIt() {
        val coord = AudioCoordinator()
        coord.onCallStarted()

        val media = FakeMediaController(isPlaying = true)
        coord.registerMediaController(media)
        assertEquals(1, media.pauseCalls)
        assertFalse(media.isPlaying)

        coord.onCallEnded()
        assertEquals(1, media.resumeCalls)
        assertTrue(media.isPlaying)
    }

    @Test
    fun notificationChimePolicyAndDuckingFollowPriorityHierarchy() {
        val coord = AudioCoordinator()
        val media = FakeMediaController(isPlaying = true)
        coord.registerMediaController(media)

        // Idle + media playing -> FULL chime + duck media
        assertEquals(NotificationAudioPolicy.FULL, coord.beginNotificationChime())
        assertTrue(media.ducked)
        coord.onNotificationChimeFinished()
        assertFalse(media.ducked)

        // During Muse call -> SOFT chime (media already paused, not ducked)
        coord.onCallStarted()
        assertEquals(NotificationAudioPolicy.SOFT, coord.beginNotificationChime())
        assertFalse(media.ducked)
        coord.onNotificationChimeFinished()
        coord.onCallEnded()

        // During ringing alert -> SUPPRESS chime
        coord.onAlertRingingStarted()
        assertEquals(NotificationAudioPolicy.SUPPRESS, coord.beginNotificationChime())
        coord.onAlertRingingStopped()
    }
}
