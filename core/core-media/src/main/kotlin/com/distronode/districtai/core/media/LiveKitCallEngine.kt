// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.core.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.view.View
import io.livekit.android.LiveKit
import io.livekit.android.audio.AudioSwitchHandler
import io.livekit.android.e2ee.E2EEOptions
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.renderer.TextureViewRenderer
import io.livekit.android.room.Room
import io.livekit.android.room.participant.Participant
import io.livekit.android.room.participant.RemoteParticipant
import io.livekit.android.room.track.RemoteVideoTrack
import io.livekit.android.room.track.LocalVideoTrack
import io.livekit.android.room.track.Track
import com.twilio.audioswitch.AudioDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The one place in the app that talks to the LiveKit SDK.
 *
 * ⛔ THIN BY POLICY, NOT BY ACCIDENT. A real `Room` cannot be built off a device (`LiveKit.create`
 * loads libwebrtc's natives), so `LiveKitCallEngineTest` reaches this class only through MockK
 * mocks of the SDK, and every line added here is one more SDK behaviour a mock has to stand in
 * for. Anything that can be a pure function belongs in [toMediaParticipant]-style mappers or in
 * the consumer's ViewModel. This class only forwards.
 *
 * ⚠️ The [scope] outlives composables but not the call: the owning ViewModel passes its
 * own scope and cancels it on clear, which tears down the event collection with it.
 */
class LiveKitCallEngine(
    context: Context,
    private val scope: CoroutineScope,
) : CallEngine {

    private val appContext: Context = context.applicationContext

    private val room: Room = LiveKit.create(appContext)

    private val _connectionState =
        MutableStateFlow<CallConnectionState>(CallConnectionState.Idle)
    override val connectionState: StateFlow<CallConnectionState> = _connectionState.asStateFlow()

    private val _participants = MutableStateFlow<List<MediaParticipant>>(emptyList())
    override val participants: StateFlow<List<MediaParticipant>> = _participants.asStateFlow()

    private val _isMicrophoneEnabled = MutableStateFlow(false)
    override val isMicrophoneEnabled: StateFlow<Boolean> = _isMicrophoneEnabled.asStateFlow()

    private val _isCameraEnabled = MutableStateFlow(false)
    override val isCameraEnabled: StateFlow<Boolean> = _isCameraEnabled.asStateFlow()

    private var eventsJob: Job? = null

    @Suppress("TooGenericExceptionCaught")
    override suspend fun connect(url: String, token: String, e2eeKeyBase64: String?) {
        _connectionState.value = CallConnectionState.Connecting
        // ⛔ SET ON THE ROOM BEFORE `connect`, AND THAT ORDERING IS THE WHOLE MECHANISM. The SDK
        // builds its E2EEManager INSIDE `Room.connect`, from `getCurrentRoomOptions()`, which reads
        // this mutable field — verified in the 2.28.0 AAR (`Room$connect$2` offsets 454-561: read
        // current options, null-check `e2eeOptions`, then `E2EEManager.setup` and
        // `RTCEngine.setE2EEManager`). So the room can stay a `val` built once in the constructor
        // and still be encrypted per join, which is why this is two lines here rather than moving
        // `LiveKit.create` into this method and making `room` nullable for every other member.
        // ⛔ There is no Android equivalent of the web's `setE2EEEnabled(true)`: a non-null
        // `e2eeOptions` at connect time IS the enable, and setting it AFTER connect does nothing.
        // ⛔ The key is a passphrase and goes in unmodified — `E2EEOptions(sharedKey = …)` builds
        // the default BaseKeyProvider and calls `setSharedKey`, which UTF-8-encodes it and derives
        // via PBKDF2. Decoding it here would silently desync this client from the web and the agent.
        // ⛔ ASSIGNED UNCONDITIONALLY, INCLUDING THE `null` BRANCH, AND THAT ELSE IS NOT TIDINESS.
        // `room` is a long-lived `val`, so `e2eeOptions` SURVIVES a disconnect. An `if` with no
        // `else` would leave a previous room's key installed on the next join: an encrypted `meet_`
        // followed by answering a `call_` on the same engine would encrypt that call against a key
        // no other participant holds — the SIP bridge and the agent would receive undecryptable
        // media, which presents as one-way dead air rather than as an error. The engine's contract
        // is one instance per call, so this should be unreachable; it is written explicitly because
        // the failure it prevents is silent and the cost of the `else` is nothing.
        // ⚠️ `?.let` RATHER THAN AN `if`, SO THE null BRANCH IS AN ASSIGNMENT AND NOT AN OMISSION.
        // `sharedRoomKey` owns the decision (and is unit-tested); this line only installs it.
        room.e2eeOptions = sharedRoomKey(e2eeKeyBase64)?.let { E2EEOptions(sharedKey = it) }
        eventsJob?.cancel()
        eventsJob = scope.launch {
            room.events.collect { event ->
                when (event) {
                    is RoomEvent.Reconnecting ->
                        _connectionState.value = CallConnectionState.Reconnecting
                    is RoomEvent.Reconnected ->
                        _connectionState.value = CallConnectionState.Connected
                    is RoomEvent.Disconnected ->
                        _connectionState.value =
                            CallConnectionState.Disconnected(event.reason?.name)
                    is RoomEvent.ParticipantConnected,
                    is RoomEvent.ParticipantDisconnected,
                    is RoomEvent.TrackSubscribed,
                    is RoomEvent.TrackUnsubscribed,
                    is RoomEvent.ActiveSpeakersChanged,
                    is RoomEvent.TrackMuted,
                    is RoomEvent.TrackUnmuted,
                    -> refreshParticipants()
                    else -> Unit
                }
            }
        }
        try {
            join(url, token)
            _connectionState.value = CallConnectionState.Connected
            refreshParticipants()
        } catch (t: Throwable) {
            // Deliberately Throwable: whatever the SDK throws (its own exception types,
            // IO, cancellation), the UI's single source of truth must read Failed before
            // the caller sees the error — a state flow left on Connecting renders a
            // spinner over a call that will never happen. Rethrown unchanged.
            _connectionState.value = CallConnectionState.Failed(t.message)
            throw t
        }
    }

    /**
     * [Room.connect], returning only when the SDK's join has ended, a cancelled one included.
     *
     * ⛔ THE SDK DOES NOT WAIT FOR ITS OWN JOIN WHEN THE CALLER IS CANCELLED. `Room.connect` runs the
     * join in the room's scope and cancels it only as it returns (Room.kt 2.32.0, `connectJob`), so
     * the join's work can still be running then, and a caller that goes on to [release] frees the
     * room under it. So the SDK's call is kept out of the caller's cancellation: that leaves the
     * room, which cancels the join, and then waits for it.
     *
     * ⚠️ THE ROOM IS LEFT AGAIN ONCE THE JOIN HAS ENDED: the join may have connected it after the
     * first disconnect, or that one may have thrown. On a room already left, the SDK's disconnect
     * returns at once. One that throws does not end the wait, and goes to the caller on the
     * cancellation, as suppressed.
     */
    private suspend fun join(url: String, token: String) {
        val joining = CoroutineScope(currentCoroutineContext() + NonCancellable)
            .async(start = CoroutineStart.UNDISPATCHED) { runCatching { room.connect(url, token) } }
        val joined = try {
            joining.await()
        } catch (cancelled: CancellationException) {
            runCatching { room.disconnect() }.onFailure(cancelled::addSuppressed)
            withContext(NonCancellable) { joining.join() }
            runCatching { room.disconnect() }.onFailure(cancelled::addSuppressed)
            throw cancelled
        }
        joined.getOrThrow()
    }

    override suspend fun disconnect() {
        eventsJob?.cancel()
        eventsJob = null
        room.disconnect()
        _connectionState.value = CallConnectionState.Disconnected()
    }

    override fun release() {
        room.release()
    }

    override suspend fun setMicrophoneEnabled(enabled: Boolean) {
        // ⛔ WITHOUT THE PERMISSION THE SDK STILL PUBLISHES, A TRACK THAT CARRIES NOTHING (it only logs a
        // warning, LocalAudioTrack.kt 2.32.0), and answers true. So the microphone would read as on.
        if (enabled && !appContext.mayRecord()) return
        // ⚠️ THE SDK ANSWERS FALSE FOR A CHANGE IT COULD NOT MAKE, which leaves the microphone where it was.
        if (room.localParticipant.setMicrophoneEnabled(enabled)) _isMicrophoneEnabled.value = enabled
    }

    override suspend fun setCameraEnabled(enabled: Boolean) {
        // ⚠️ As for the microphone: false is a change that was not made.
        if (room.localParticipant.setCameraEnabled(enabled)) _isCameraEnabled.value = enabled
    }

    override suspend fun flipCamera() {
        val track = room.localParticipant
            .getTrackPublication(Track.Source.CAMERA)?.track as? LocalVideoTrack
        track?.switchCamera()
    }

    override fun setSpeakerphoneOn(on: Boolean) {
        // ⚠️ The known audio-routing contention point (AudioSwitch vs Telecom); see the
        // interface KDoc. This selects through the SDK's handler; the Telecom milestone
        // must confirm on-device that Telecom is not simultaneously routing.
        val handler = room.audioHandler as? AudioSwitchHandler ?: return
        val devices = handler.availableAudioDevices
        val target = if (on) {
            devices.firstOrNull { it is AudioDevice.Speakerphone }
        } else {
            devices.firstOrNull { it is AudioDevice.Earpiece }
                ?: devices.firstOrNull { it !is AudioDevice.Speakerphone }
        }
        if (target != null) handler.selectDevice(target)
    }

    private fun refreshParticipants() {
        _participants.value =
            room.remoteParticipants.values.map { it.toMediaParticipant(::initRenderer) }
    }

    /**
     * ⛔ THE ONE CAST TO AN SDK TYPE, AND IT LIVES HERE BY DESIGN. `VideoTrackHandle.initRenderer`
     * is declared over `android.view.View` so the model file stays SDK-free; the only view ever
     * passed to it is the `TextureViewRenderer` that [VideoTile] constructs, which is a
     * `TextureView`. A different view would be a programming error inside this module, and the
     * cast is where it would surface rather than being silently ignored.
     */
    private fun initRenderer(view: View) {
        (view as? TextureViewRenderer)?.let { room.initVideoRenderer(it) }
    }
}

private fun Context.mayRecord(): Boolean =
    checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/**
 * Pure mapping from an SDK participant to the UI model, separated so the shape rules
 * (name blank→null, first subscribed video wins) read in one place. Tested through the engine
 * with mocked participants.
 */
private fun RemoteParticipant.toMediaParticipant(
    initRenderer: (View) -> Unit,
): MediaParticipant {
    val video = videoTrackPublications
        .firstOrNull { (pub, _) -> pub.subscribed }
        ?.second as? RemoteVideoTrack
    return MediaParticipant(
        identity = identity?.value ?: "",
        name = name?.takeIf { it.isNotBlank() },
        isSpeaking = isSpeaking,
        isMicrophoneEnabled = isMicrophoneEnabled,
        // ⚠️ The room's renderer initialiser rides along with the track — see the ⛔ on
        // `VideoTrackHandle.initRenderer`. It is deliberately NOT part of the handle's equality:
        // two handles for the same track sid are the same tile to Compose regardless of which
        // refresh produced them, and including a lambda would make every refresh unequal.
        videoTrack = video?.let { VideoTrackHandle(it, it.sid ?: it.name, initRenderer) },
        // ⚠️ The SDK's own classification, not an identity-prefix guess — see the ⛔ on
        // `MediaParticipant.isAgent`. The transcription Companion is the only AGENT this product
        // puts in a meet_ room today, but the kind covers every service participant.
        isAgent = kind == Participant.Kind.AGENT,
    )
}
