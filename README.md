# Runtime Analyzer

A native Android companion for collecting system-visible diagnostics during an Ascent reading session. Independent from Ascent and the reader being observed.

## Capture workflow
1. Start Shizuku using Android Wireless debugging.
2. Open Runtime Analyzer; grant overlay permission and Shizuku authorization.
3. Confirm the target package. Default: `com.rlmobile.ascent`; change it if the installed build has another application ID.
4. Select 30–600 seconds (default 180).
5. Show the floating button, positioned at top-center. Drag it if it overlaps a control.
6. Open Ascent and tap **ANALYZE**. Long-press the bubble or use Stop to end early.
7. Wait for the completion notification. Use **Export session ZIP** to share every captured file.

## Collected data
- Full system logcat stream during the capture.
- Perfetto trace attempt for scheduler, CPU frequency/idle, activity/window, graphics, view, binder and HAL categories.
- Initial snapshots: process list, target PID, activity state, CPU snapshot/info, memory info, thermal service, GPU service, SurfaceFlinger, NNAPI service, package metadata, app memory and gfxinfo.
- Periodic top, app memory, gfxinfo and thermal snapshots.
- Timestamped CSV timeline, session metadata, capture errors and Perfetto status.

## Platform limitations
The tool uses Shizuku shell access; it does not inject into Ascent or inspect its private memory. Android and Samsung firmware may restrict dumpsys services, process files, GPU counters and NNAPI diagnostics. Perfetto may reject unsupported data sources or output mode; inspect `perfetto_status.txt`. Missing GPU/NPU counters mean **unknown**, not proof that a unit was idle.

ONNX execution-provider details, OCR model identity, and the exact inpainting algorithm are not guaranteed to appear in system traces. Those require matching logs, static app-library analysis, or instrumentation inside Ascent. The tool records evidence; it does not infer a hidden algorithm from processor usage alone.

## Build
GitHub Actions produces a debug APK artifact named `Runtime-Analyzer-debug` after a push to `main`.
