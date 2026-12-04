/// What Android did with the microphone type of the foreground service that holds an active
/// call. Android only.
///
/// - [granted]: the service runs with the microphone type, so the call keeps the microphone
///   while the app is in the background.
/// - [rejected]: Android refused the microphone type (Android 14+ does this when the service is
///   promoted while the app is in the background). The service runs with the phone-call type
///   only, and the call has no microphone while the app is in the background.
/// - [missingPermission]: the RECORD_AUDIO permission is not granted, so the microphone type was
///   not requested.
/// - [notRequired]: the Android version has no microphone foreground service type, or the
///   service does not request it.
enum CallkeepMicrophoneServiceStatus { granted, rejected, missingPermission, notRequired }

/// The outcome of one foreground promotion of the service that holds the active call [callId].
class CallkeepMicrophoneServiceEvent {
  const CallkeepMicrophoneServiceEvent(this.callId, this.status);

  final String callId;
  final CallkeepMicrophoneServiceStatus status;

  @override
  bool operator ==(Object other) =>
      other is CallkeepMicrophoneServiceEvent && other.callId == callId && other.status == status;

  @override
  int get hashCode => Object.hash(callId, status);

  @override
  String toString() => 'CallkeepMicrophoneServiceEvent(callId: $callId, status: ${status.name})';
}
