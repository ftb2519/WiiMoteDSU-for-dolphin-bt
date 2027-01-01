import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

class BluetoothDsuController extends ChangeNotifier {
  BluetoothDsuController() {
    _channel.setMethodCallHandler(_handleNativeCall);
  }

  static const MethodChannel _channel = MethodChannel('wiimote_dsu/bluetooth');

  bool _enabled = false;
  String _status = 'off';
  String? _error;

  bool get enabled => _enabled;
  String get status => _status;
  String? get error => _error;

  String get statusLabel {
    if (_status == 'error') return _error ?? 'Bluetooth error';
    switch (_status) {
      case 'listening':
        return 'Listening for a paired device';
      case 'connected':
        return 'Connected';
      case 'off':
        return 'Off';
      default:
        return _status;
    }
  }

  Future<void> setEnabled(bool value) async {
    if (value == _enabled) return;
    if (!value) {
      try {
        await _channel.invokeMethod<void>('stop');
      } catch (e) {
        _error = e.toString();
      }
      _enabled = false;
      _status = 'off';
      notifyListeners();
      return;
    }

    try {
      await _channel.invokeMethod<void>('start');
      _enabled = true;
      _status = 'listening';
      _error = null;
    } catch (e) {
      _enabled = false;
      _status = 'error';
      _error = e.toString();
    }
    notifyListeners();
  }

  Future<void> openBluetoothSettings() async {
    try {
      await _channel.invokeMethod<void>('openBluetoothSettings');
    } catch (e) {
      _error = e.toString();
      notifyListeners();
    }
  }

  Future<void> _handleNativeCall(MethodCall call) async {
    if (call.method != 'status') return;
    final arguments = call.arguments;
    if (arguments is Map) {
      _status = arguments['status']?.toString() ?? _status;
      _error = arguments['message']?.toString();
      if (_status == 'off') _enabled = false;
      notifyListeners();
    }
  }

  @override
  void dispose() {
    _channel.setMethodCallHandler(null);
    super.dispose();
  }
}
