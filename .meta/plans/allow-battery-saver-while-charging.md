# AllowBatterySaverWhileCharging — design plan

Decided by Jonathan, Nov 29, 2026. Name and objective defined. Repo Jon2G/AllowBatterySaverWhileCharging created Nov 29, 2026 (main initialized with README + Android .gitignore); plan placed at `.meta/plans/allow-battery-saver-while-charging.md` on branch `meta`.

## Decisions

- **Name:** AllowBatterySaverWhileCharging.
- **Form: Magisk-format module.** Runs natively on KernelSU Next on the Pixel 11 Pro XL — no Zygisk, no metamodule needed.
- **Objective:** enable Battery Saver mode on Pixel phones even while charging.

## Objective

Android turns Battery Saver off (or refuses to enable it) while the phone is charging. The module lets Jonathan keep Battery Saver on during charging, so its restrictions stay active while the phone is plugged in.

## Proposed approach (to verify in Cursor before building)

- Find the path that disables Battery Saver when charging starts on the Pixel 11's Android version, and override it so the mode can stay enabled while charging.
- Apply at boot and re-apply when the charger state changes, so the setting survives plug/unplug cycles.
- Keep v1 simple: no companion app unless a toggle turns out to be needed — the goal is the mode staying on, not a UI.

## Open questions (Jonathan to confirm in Cursor)

1. While charging, should Battery Saver stay on for the whole charge, or only until a certain battery level?
2. Confirm the exact mechanism on the Pixel 11's Android version before coding (do not assume the pre-Android-14 path).
3. Should the module expose a quick toggle (in Settings or a companion app), or is enable-and-forget enough?

## Next steps

1. Repo + plan done (Nov 29, 2026): Jon2G/AllowBatterySaverWhileCharging, branch `meta`, plan at `.meta/plans/allow-battery-saver-while-charging.md`.
2. Prototype first: enable Battery Saver while the Pixel 11 is charging and confirm it stays on across plug/unplug.
