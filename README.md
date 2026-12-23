# PowerHub

An Android app and a Pebble watchapp for Duracell PowerHub Bluetooth jump starters (the ones sold at
Costco), made because the original PowerHub app stopped working.

## Pairing

The jump starter only accepts a new phone in pairing mode: hold its Bluetooth button for 3 seconds until
the blue light blinks. PowerHub pairs with it then, so later connections work without pairing mode.

## What it shows

- **Battery level**, live while connected, and from the jump starter's Bluetooth advertisement every few hours in the background.
- **Clamp status**: cable unplugged, clamps off the battery, ready to jump, reversed, short circuit, low voltage, charging back, too hot.
- **Cell temperature** in °F or °C.
- Model and firmware version.

## Alerts

- **Safety warnings** while jumping (reversed clamps, short circuit, over-temperature, low voltage).
- **Battery alerts** when it drops below 60 % and 30 %, and when it's full (only 10 am – 8 pm).
- **Recharge reminder** if it hasn't been full for 1, 3 or 6 months.

## Pebble

The watchapp (`watch/`) shows the battery, clamp status and temperature, buzzes on a safety warning, and
has the jump-start steps one press away (DOWN). SELECT or UP refreshes.

A Pebble can't talk to the jump starter itself, so it asks the phone app through the Pebble app
(classic PebbleKit). Turn on **Settings → Watch link** in PowerHub; the first time, the Pebble app may ask
you to allow PowerHub under *Watch app permissions*.

## How it talks to the jump starter

PowerHub only listens; it never writes anything to the jump starter.

| What | Where |
| --- | --- |
| Advertisement | manufacturer ID 1978 (0x07BA), byte 6 = battery % |
| Live status | service `6e400001-b5a3-f393-e0a9-d40124dc5631`, notify characteristic `6e400003-…` |
| Status bytes | [4] clamp cable plugged in, [5] clamp status 0–6, [6] battery %, [9] cell temperature °C (confirmed on a BB810-QI4A, firmware 1.21) |
| Device info | standard 0x180A: model 0x2A24, hardware 0x2A27, firmware 0x2A28 |

Clamp status: 0 not connected · 1 connected correctly · 2 reversed · 3 short circuit · 4 low voltage ·
5 charging back · 6 over temperature.

Firmware updates aren't supported.

## Building

- Android: `cd android && ./gradlew assembleRelease` (JDK 21, Android SDK 37.2).
- Pebble: `cd watch && pebble build`. `POWERHUB_DEMO=1 pebble build` builds a demo copy that cycles
  through sample screens; GitHub Actions uses it to put screenshots for every watch on the `screens` branch.

Not affiliated with Duracell. Licensed under the GPL-3.0.
