# Whisper Benchmark 0.2.8 — Hexagon CPY repair

Base: 6b18d6a7b3a1a24c0f2ab561402995bb71e26432 (bench-v0.2.7), branch benchmark. Android application ID unchanged.

## Root cause
HTP0 v81 initialized; the scheduler aborted on a preallocated cross-attention KV-cache CPY. Kcross is FP32 1280 x 1500; destination is an FP16 view with 1920000 elements. Host predicate and DSP dispatch rejected mixed precision with differing shapes. Transposed Vcross is another relevant case.

## Changes
- Host and DSP updated together. Mixed FP16/FP32 CPY follows flattened logical element order using 4D strides and view-adjusted pointers. Equal element counts required. Full contiguous HVX spans, scalar stride-aware tails; existing same-type paths unchanged.
- Direct HTP preflight before model initialization: five tests (same shape, exact KV shape, reverse conversion, transposed input, padded destination). Offset and sentinel checks, CPU-representable reference values; each must confirm DSP-completed operations. No scheduler CPU fallback for these tests.
- AUTO, HMX-preferred, HVX, experimental Flash Attention, explicit encoder/CPU-decoder profiles. HMX preference is not proof of HMX execution.
- Compact native logging, optional verbose tensor diagnostics, last-run native logs exportable as ZIP.
- Actual HTP architecture after initialization, existing DSP-completed operation validation, combined conv/encoder/cross and decoder timing, unchanged power and CPU-reference validation.
- Version code 14 / 0.2.8-bench. Existing CI builds host and both DSP skeletons from the same commit, assembles and signs APK, and publishes a prerelease on success.

## Validation / limitations
Source-level repair pending compilation and device tests. No physical hardware test performed during authoring. Preflight runs on device, not CI runner. CPU comparison is not human-reference WER. Separate HMX/HVX/CPU operation counts, DMA timings, per-stage cross timing, MUL_MAT/Flash Attention numerical microtests and upstream rebase are not implemented. No assertion suppression. No claim of full NPU offload or performance improvement. Original host/DSP revision retained for compatibility.
