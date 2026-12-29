# Changelog

## 1.1.0 - 2026-12-29

### Added

- Poll RSSI: signal strength from the attached radio over XNL/XCMP, shown per radio.
  Needs your own Motorola developer key. Off by default.
- Poll noise floor: estimated from RSSI while the channel is quiet. Off by default.
- Bread crumb trail: heatmap-coloured markers labelled in dBm. Off by default.
- Separate GPS and RSSI status lights for each radio.
- `tools/radio_sim.py`, a simulated radio for testing GPS, RSSI and noise.

### Changed

- Built for ATAK 5.9.0. It will not load in ATAK 5.6.0.

## 1.0.3 - 2026-12-29

### Fixed

- Radios in the southern hemisphere were plotted at the wrong latitude, e.g. -22° shown
  at -68°. LRRP latitude is a hemisphere flag plus a 31-bit magnitude, not two's
  complement. Northern latitudes and all longitudes were unaffected.
  ([#1](https://github.com/Cloud-RF/Trbotak-plugin/issues/1))
- The Simulate button now encodes southern latitudes the way a real radio does.
- `LRRP.md` corrected to describe the latitude format.
- The build no longer depends on a hardcoded ATAK SDK path in `gradle.properties`. When
  building outside the SDK's `samples/` directory, set `takdev.plugin` and `sdk.path` in
  `local.properties`.
