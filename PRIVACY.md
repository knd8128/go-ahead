# Privacy policy — Go Ahead

Last updated: 2026-11-30.

Go Ahead is an Android app that records audio from an Omi pendant over Bluetooth, keeps the
audio on the phone and transcribes it on the phone. It is not for sale and has no accounts,
no backend, no ads and no analytics.

## What the app stores

- The audio it receives from the pendant, and the text it transcribes from that audio.
- Both stay in the app's private storage on the phone. The developer never receives them.

## What leaves the phone

Nothing, unless the user sends it:

- **Export.** The user can share audio or text to another app (messaging, storage) with
  Android's share sheet. Where it goes after that is up to the user and that app.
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

Uninstalling the app, or clearing its storage in Android's settings, deletes everything it kept
on the phone. Files already copied to Drive or exported stay where the user put them.

## Contact

Open an issue at <https://github.com/knd8128/go-ahead/issues>.
