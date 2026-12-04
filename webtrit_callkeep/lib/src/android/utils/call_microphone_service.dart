import 'dart:io' show Platform;

import 'package:webtrit_callkeep_platform_interface/webtrit_callkeep_platform_interface.dart';

/// Tells whether Android lets the foreground service of an active call use the microphone, and
/// asks again when it does not.
///
/// On Android 14+ the service that holds an active call cannot get the microphone type when it is
/// promoted while the app is in the background. The call then has no microphone until the app
/// is in the foreground. This is an Android-only feature set.
class CallMicrophoneService {
  /// The singleton constructor of [CallMicrophoneService].
  factory CallMicrophoneService() => _instance;

  CallMicrophoneService._();

  static final _instance = CallMicrophoneService._();

  /// The [WebtritCallkeepPlatform] instance used to perform platform specific operations.
  static WebtritCallkeepPlatform get platform => WebtritCallkeepPlatform.instance;

  /// The outcome of each foreground promotion of the service, per call. See
  /// [WebtritCallkeepPlatform.microphoneServiceEvents]. Empty on other platforms.
  Stream<CallkeepMicrophoneServiceEvent> get events {
    if (!Platform.isAndroid) {
      return const Stream.empty();
    }
    return platform.microphoneServiceEvents;
  }

  /// Promotes the service that holds the active call [callId] again and returns the outcome, or
  /// `null` when no active-call service holds [callId]. See
  /// [WebtritCallkeepPlatform.retryMicrophoneService]. Returns `null` on other platforms.
  Future<CallkeepMicrophoneServiceStatus?> retry(String callId) {
    if (!Platform.isAndroid) {
      return Future.value();
    }
    return platform.retryMicrophoneService(callId);
  }
}
