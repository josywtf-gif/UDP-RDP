package com.udprdp.codecprobe

import android.media.*
import kotlin.math.*

/** Shared deterministic test audio. Never started by normal streaming. */
object GameStressAudio {
    fun start():AudioTrack {
        val rate=48000;val pcm=ShortArray(rate)
        for(i in 0 until 2880){val ramp=minOf(1.0,i/240.0,(2879-i)/240.0);pcm[i]=(sin(i*2.0*PI*880/rate)*ramp*3000).toInt().toShort()}
        val track=AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_ALL).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size*2).build()
        try {
            check(track.state==AudioTrack.STATE_NO_STATIC_DATA||track.state==AudioTrack.STATE_INITIALIZED)
            check(track.write(pcm,0,pcm.size)==pcm.size)
            check(track.state==AudioTrack.STATE_INITIALIZED)
            check(track.setLoopPoints(0,pcm.size,-1)==AudioTrack.SUCCESS)
            track.play()
            check(track.playState==AudioTrack.PLAYSTATE_PLAYING)
            return track
        } catch(e:Exception){track.release();throw e}
    }
}
