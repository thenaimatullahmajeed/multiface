# MultiFace Save

Android app for a team without laptops: paste a link to a post of the office's
own Instagram or TikTok account, and it is saved to the Gallery in the largest
size the site has, with its metadata removed. Groq writes titles, a caption and
hashtags to copy with one press.

- `./build.sh debug` or `./build.sh release` builds it (Android SDK 35, Java 17).
- `test/core.sh` checks links, captions and the metadata cleaner.
- `test/phone.py` runs the whole app on an emulator against copies of the sites.

Metadata means tags, location, device, dates and ids. The picture and the sound
stay as they are.
