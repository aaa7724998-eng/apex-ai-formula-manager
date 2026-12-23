# Apex AI Formula Manager

2D top-down tactical evolutionary AI Formula Racing Manager for **Android 16 (API 36)**, engineered and tuned for **POCO X8 Pro Max** (`6.83" 2772×1280 120Hz AMOLED`, `arm64-v8a`).

## Architecture
- **`:sim-core`** (pure Kotlin/JVM, zero Android dependencies):
  - Deterministic 60Hz (`FIXED_DT = 1/60s`) Frenet `(s, d)` physics engine with `Xoshiro256**` PRNG and zero-allocation inner loop.
  - 20 unique validated circuits (`sim-core/src/main/resources/tracks/tracks_default.json`) with closed centripetal Catmull-Rom 2048-point uniform arc-length LUT.
  - Dynamic weather state machine (`DRY`, `LIGHT_RAIN`, `HEAVY_RAIN`), `trackWetness`, car-cleared `racingLineDryness`, non-linear tyre wear cliffs, and mandatory 2-dry-compound rule with wet-race exemption.
  - 8D evolvable AI `StrategyGenome` coupled directly to physics, updated post-race via reward-delta momentum Evolution Strategies.
  - Wheel-to-wheel racecraft (`RacecraftEngine`), teammate orders/rivalry, Smart Auto-Advisor, R&D with Cost Cap/ATR/wind-tunnel correlation errors/component wear/regulation resets, aging & Hall of Fame.
- **`:app`** (Jetpack Compose Material 3 dark motorsport telemetry UI):
  - `enableEdgeToEdge()`, `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS` (no deprecated `SHORT_EDGES`), transient immersive bars, active 120Hz mode selection.
  - Dedicated single-threaded 60Hz simulation dispatcher + double-buffered Draw-Phase 120fps interpolation (`Track2DCanvas` with zero outer Compose recomposition).
  - ~6.6Hz throttled timing tower & slide-out `TelemetryDrawer` (throttle/brake trace, tyre temp/wear, lap comparison, 16-sector apex offset heatmap, 8D genome & evolution history).
  - `PowerManager.addThermalStatusListener` automatic particle/effect throttling.
  - Atomic `kotlinx.serialization` JSON persistence (`write .tmp → fsync → atomic move`) + Android SAF save & naming pack JSON export/import.
  - **Naming Pack (Option B)**: Original realistic names by default + bundled `real_style_override.json` editable template in Settings.

## Local Verification Commands
```bash
# Run all :sim-core JVM tests (20 tracks, determinism, tyre/weather/rules, 30-race evolution, 10-season marathon)
./gradlew :sim-core:test --console=plain

# Run :app unit tests and build R8-minified ARM64 release APK
./gradlew :app:testDebugUnitTest :app:assembleRelease --console=plain
```

## Permanent Release Signing Secrets (GitHub Actions)
To enable in-place APK upgrades without uninstalling, configure these four repository Secrets under **Settings → Secrets and variables → Actions**:
1. `SIGNING_KEYSTORE_BASE64` — Base64-encoded `.jks` / `.keystore` file (`base64 -w0 release.jks`)
2. `SIGNING_KEYSTORE_PASSWORD` — Keystore password
3. `SIGNING_KEY_ALIAS` — Signing key alias
4. `SIGNING_KEY_PASSWORD` — Key password

If unset, CI automatically generates an ephemeral keystore, signs with APK Signature Scheme v2/v3, runs `zipalign -p -f 4` and `apksigner verify --verbose`, and attaches a reminder to export your save JSON before upgrading.
