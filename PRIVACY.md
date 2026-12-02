# Privacy policy — Go Ahead

Last updated: 2026-12-02.

Go Ahead is an Android app that records audio from an Omi pendant over Bluetooth, or from the
phone's own microphone, keeps the audio on the phone and transcribes it on the phone. It is not
for sale and has no accounts, no backend, no ads and no analytics.

## What the app stores

- The audio it receives from the pendant, and the text it transcribes from that audio.
- The audio the phone's own microphone records, when the user starts it from the app. The
  microphone is only ever open while that recording is running, with a notification showing.
- If the user turns «Save where it was recorded» on, the place each recording started:
  coordinates, accuracy and the time. The app asks for location permission only then, takes a
  fix when a recording starts and at most every ten minutes while it runs, and never while it is
  not recording.
- All of it stays in the app's private storage on the phone. The developer never receives it.

## What leaves the phone

Nothing, unless the user sends it:

- **Export.** The user can share audio or text to another app (messaging, storage) with
  Android's share sheet. Where it goes after that is up to the user and that app. When «Save
  where it was recorded» is on, an export also carries a text file with the places of the
  conversations it covers.
- **Google Drive copy (optional).** If the user turns it on and signs in with Google, the app
  copies the audio and text it produced to a folder in **the user's own Google Drive**. It asks
  only for the `drive.file` permission, which lets it see and change only the files it created
  itself, never the rest of the user's Drive. The copy goes straight from the phone to Google;
  no server of the developer is involved. Turning it off, or removing the app's access in the
  Google Account settings, stops it.

## Google user data

Data obtained through Google APIs is used only to upload the user's own recordings and
transcripts to the user's own Drive. It is not shared with anyone, not used for advertising,
and not used to train any model. Go Ahead's use of information received from Google APIs
adheres to the [Google API Services User Data Policy](https://developers.google.com/terms/api-services-user-data-policy),
including the Limited Use requirements.

## Deleting data

In the app, Settings → «Recordings on this phone» shows what is kept and deletes it by date:
audio, text and places together. Uninstalling the app, or clearing its storage in Android's
settings, deletes everything it kept on the phone. Files already copied to Drive or exported stay where the user put them.

## Contact

Open an issue at <https://github.com/knd8128/go-ahead/issues>.
