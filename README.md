# V-Strom Co-pilot

Android app that shows Google Maps turns, and a few extras, on the stock Suzuki V-Strom SX 250 cluster over Bluetooth. Needs Android 13 or newer. Nothing on the bike is modified.

**Tested on one V-Strom SX 250.** On rides, the connection, turn arrow, turn distance and arrival time worked. A reminder, street names and song names have been seen on the cluster in a parked test. Do the parked test on your own bike before riding with it.

## Set up

1. Install `app/build/outputs/apk/debug/app-debug.apk`.
2. Open it, enter your name, and follow "Finish setting up".
   Choose "Allow all the time" for location, so lane and bump warnings work with the phone in your pocket.
   If Android blocks notification access as a "restricted setting", open the app's info page, tap ⋮, then "Allow restricted settings".
3. Force stop Suzuki Ride Connect. Only one app can hold the bike's connection.
4. Switch the ignition on, tap "Find my bike", and pick the name starting `SBM01`. There is no pairing code.

After that, the app wakes and connects by itself once the bike is on and nearby. Side-lane, speed and bump warnings work on every ride. Start navigating in Google Maps to see turns too. Without the bike it stays off. "Disconnect" keeps it off until you open the app or end a Google Maps trip. It stops about 3 minutes after the bike is switched off.

## Parked test (Bike tab)

Do this standing still, with the ignition on. It is blocked while the bike moves.

1. **Arrows:** step through the 52 icons and mark each one right or wrong. Photos help: the distance shows the icon number times ten.
2. **Countdown:** the distance should fall smoothly from 200 m.
3. **Text:** other places for text, if nothing in the next step reads well. The arrival-time field only draws 5 letters, split by a colon.
4. **Reminders, streets and songs:** a warning is "!" with short words where the arrival time stands, unless a turn is within 150 m, when the arrow stays. A bump warning sends one message, BUMP AHEAD. A slow-down warning ignored twice does too: SLOW DOWN or RIDE SLOW on the bottom row for about 10 seconds. The cluster writes SMS above every message and blinks its lamp, which can't be changed from the phone, so street and song names, which are messages too, are off until you switch them on in Settings. The app asks the cluster to stop the lamp after about 3 blinks. That is not yet confirmed on the bike.
5. **Word above the call screen:** only for the incoming-call screen, where the cluster writes its own word, such as CALLER.
6. **Calls:** turn on "Show callers" only if the test call appears and goes away.

Then ride a short, familiar route before relying on it. If the cluster and the road disagree, trust the road.

## Where things come from

| What | Source |
|---|---|
| Route, traffic, rerouting, turn distances | Google Maps' navigation notification |
| Turn direction | Google Maps' arrow picture. If it isn't recognised, no arrow is shown |
| Speed, fuel bars, odometer, engine temperature | The bike |
| Lanes and residential streets for reminders | OpenStreetMap, looked up by rough position |
| Side lanes for SIDE LANES, RIDE SLOW | OpenStreetMap: every road, lane or gap that opens onto the next 300 m. With many, the limit drops: 100 to 80, 80 to 60, 60 to 50, 50 to 40, and 40 or 35 to 30 |
| Fast roads for JUST SLOW DOWN A BIT | 100 on an expressway, 80 on it after half a minute or more of slow traffic, 80 on highways. A lower posted limit in OpenStreetMap wins. The app can't tell where bikes are banned |
| Crowded traffic for JUST SLOW DOWN A BIT | Your own stop-and-go speed. Google doesn't share live traffic with other apps |
| Song names | The music app's own "now playing", read through notification access |
| Offline routes (Ride tab), and Road view | OpenStreetMap |

Battery: while Google Maps leads, the app reads the GPS that Maps already keeps on. Without directions it keeps GPS on itself, only while the bike is moving and for 2 minutes after. Streets it has fetched are saved, so reminders start at once on roads you've ridden before.

After a ride, the app's private folder has `diary.txt` (what the cluster was told and why) and `maps-raw.txt` (what Maps sent). They never leave the phone.

Privacy: rides, fuel and bumps stay on the phone. Map servers get places and rough positions, never your name.

## Limits

- The cluster can't draw maps or emoji. The 🤙 appears on the phone.
- Wording such as "Turn left" is only understood in English. Arrow pictures and arrival work in any language.
- If Google changes its notification, arrows may disappear until the app is updated. New pictures can be named in Settings.
- Rerouting a built-in route needs signal.

## Message slots for other apps

`contentResolver.call(Uri.parse("content://app.copilot.vstrom.slots"), "show", "RAIN BY 7PM", null)`

Nothing shows until you allow that app in Settings.

## Build

Set `JAVA_HOME` to Android Studio's `jbr` folder, then run `./gradlew :app:testDebugUnitTest :app:assembleDebug`.

Frame layouts and Maps text patterns are adapted from [StromX](licenses/StromX-MIT.txt) (MIT). The recorded lines were made with [Kokoro](https://github.com/hexgrad/kokoro) (Apache 2.0). Icon numbers come from the notes in REDLINE, which has no licence, so none of its code is used.
