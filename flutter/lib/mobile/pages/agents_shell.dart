import 'package:flutter/foundation.dart';
import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../common.dart';
import '../../models/platform_model.dart';

const _kHostOption = 'pocketagent-host';
const _channel = MethodChannel('pocketagent');

/// Shows the Claude, DeepInfra and Desktop tabs served by the PC, with the regular RustDesk app
/// kept behind them.
class AgentsShell extends StatefulWidget {
  static final shellKey = GlobalKey<AgentsShellState>();

  final Widget rustdesk;

  AgentsShell({required this.rustdesk}) : super(key: shellKey);

  static Future<void> enterFullScreen() async {
    if (!isAndroid) return;
    await SystemChrome.setPreferredOrientations(
        [DeviceOrientation.landscapeLeft, DeviceOrientation.landscapeRight]);
    await _channel.invokeMethod('full_screen', true);
  }

  static Future<void> leaveFullScreen() async {
    if (!isAndroid) return;
    await _channel.invokeMethod('full_screen', false);
    await SystemChrome.setPreferredOrientations([]);
  }

  /// Leaves the PC screen and attaches a screenshot of the display at [rect] to the Claude chat.
  static void askAboutScreen(Rect? rect) {
    closeConnection();
    shellKey.currentState?._ask(rect);
  }

  @override
  State<AgentsShell> createState() => AgentsShellState();
}

class AgentsShellState extends State<AgentsShell> {
  final _hostController = TextEditingController();
  String _host = bind.mainGetLocalOption(key: _kHostOption);
  MethodChannel? _web;
  String? _error;
  bool _showRustDesk = false;
  int _attempt = 0;

  @override
  void dispose() {
    _web?.setMethodCallHandler(null);
    _hostController.dispose();
    super.dispose();
  }

  void _ask(Rect? rect) {
    setState(() => _showRustDesk = false);
    _web?.invokeMethod('ask', {
      'x': (rect?.left ?? 0).toInt() + 1,
      'y': (rect?.top ?? 0).toInt() + 1,
    });
  }

  void _onWebCreated(int id) {
    _web?.setMethodCallHandler(null);
    _web = MethodChannel('pocketagent/web_$id')..setMethodCallHandler(_onWebCall);
  }

  Future<void> _onWebCall(MethodCall call) async {
    if (!mounted) return;
    switch (call.method) {
      case 'open_desktop':
        final address = call.arguments as String;
        if (RegExp(r'^[A-Za-z0-9.-]+$').hasMatch(address)) {
          connect(context, address);
        }
        break;
      case 'open_rustdesk':
        setState(() => _showRustDesk = true);
        break;
      case 'change_address':
        setState(() {
          _hostController.text = _host;
          _host = '';
        });
        break;
      case 'failed':
        setState(() => _error = call.arguments as String?);
        break;
    }
  }

  Future<void> _saveHost() async {
    final host = _hostController.text
        .trim()
        .toLowerCase()
        .replaceFirst(RegExp(r'^https?://'), '')
        .split('/')
        .first;
    if (!RegExp(r'^[a-z0-9-]+(\.[a-z0-9-]+)*\.ts\.net$').hasMatch(host)) {
      showToast('Enter the address setup showed, ending in .ts.net');
      return;
    }
    await bind.mainSetLocalOption(key: _kHostOption, value: host);
    if (!mounted) return;
    setState(() {
      _host = host;
      _error = null;
      _attempt++;
    });
  }

  Future<bool> _onBack() async {
    if (_showRustDesk) {
      setState(() => _showRustDesk = false);
      return false;
    }
    if (_host.isEmpty || _error != null) return true;
    return await _web?.invokeMethod<bool>('back') != true;
  }

  @override
  Widget build(BuildContext context) {
    return WillPopScope(
      onWillPop: _onBack,
      child: Stack(children: [
        Offstage(offstage: !_showRustDesk, child: widget.rustdesk),
        Offstage(offstage: _showRustDesk, child: Scaffold(body: SafeArea(child: _agents()))),
      ]),
    );
  }

  Widget _agents() {
    if (_host.isEmpty) return _addressPage();
    if (_error != null) return _errorPage();
    return AndroidView(
      key: ValueKey('$_host#$_attempt'),
      viewType: 'pocketagent/web',
      creationParams: {'host': _host},
      creationParamsCodec: const StandardMessageCodec(),
      gestureRecognizers: {
        Factory<OneSequenceGestureRecognizer>(() => EagerGestureRecognizer())
      },
      onPlatformViewCreated: _onWebCreated,
    );
  }

  Widget _page(String title, String text, List<Widget> children) => ListView(
        padding: const EdgeInsets.all(20),
        children: [
          Text(title,
              style:
                  const TextStyle(fontSize: 24, fontWeight: FontWeight.bold)),
          const SizedBox(height: 12),
          Text(text),
          const SizedBox(height: 16),
          ...children,
          const SizedBox(height: 8),
          TextButton(
              onPressed: () => setState(() => _showRustDesk = true),
              child: const Text('Open RustDesk')),
        ],
      );

  Widget _addressPage() => _page('Connect to your PC',
          'Type the address that setup showed on your PC. Make sure Tailscale is on.', [
        TextField(
          controller: _hostController,
          autocorrect: false,
          keyboardType: TextInputType.url,
          decoration: const InputDecoration(
              labelText: 'PC address', hintText: 'my-pc.tail1234.ts.net'),
          onSubmitted: (_) => _saveHost(),
        ),
        const SizedBox(height: 16),
        ElevatedButton(onPressed: _saveHost, child: const Text('Connect')),
      ]);

  Widget _errorPage() => _page(
          "Can't reach your PC",
          'Check that the PC is on, PocketAgent is running and Tailscale is connected on this phone. ($_error)',
          [
            ElevatedButton(
                onPressed: () => setState(() {
                      _error = null;
                      _attempt++;
                    }),
                child: const Text('Try again')),
            TextButton(
                onPressed: () => setState(() {
                      _hostController.text = _host;
                      _host = '';
                    }),
                child: const Text('Change PC address')),
          ]);
}
