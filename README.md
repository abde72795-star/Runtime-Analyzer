# Runtime Analyzer

Android diagnostic companion for observing an Ascent reading session on-device.

## Intended workflow
1. Install and open Runtime Analyzer.
2. Grant Display over other apps and Shizuku permission.
3. Start Shizuku using its supported wireless debugging workflow.
4. Show the floating control. It is positioned at the top-center edge to avoid reader controls.
5. Open Ascent and tap ANALYZE. The initial capture window is 180 seconds.
6. A notification is posted when capture finishes. Session files are stored under the app external-files sessions directory.

## Current prototype scope
- Floating overlay control and user-started foreground service.
- Shizuku-backed logcat capture when Shizuku permission is granted.
- Basic app-process heap sampling and session metadata.
- Capture error reporting and completion notification.

## Important limitations
This is an early prototype, not yet a complete GPU/NPU profiler. Android does not expose every vendor GPU/NPU counter to ordinary apps. Logcat and Shizuku shell access do not reveal private function calls inside Ascent. Perfetto tracing, process identification, CPU/memory sampling, NNAPI/ONNX event correlation, report export, and device-specific GPU instrumentation remain planned work. The current capture starts when the user taps the floating control; it does not yet verify that Ascent is the foreground package.

The prototype has not yet been built or device-tested. Do not treat its output as proof of a particular OCR or inpainting algorithm.
