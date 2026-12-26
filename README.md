# Family Locator

See your family's phones on a map. Every phone shows clearly that it is sharing,
and the person can pause or stop sharing at any time.

* `web/`: the website. The parent map and the phone-sharing page are the same site.
* `android/`: native Android app that keeps sharing with the screen off (optional).
* Backend: Supabase project "Arun automobile", tables `family_groups`, `family_devices`,
  `family_locations`. Locations older than 7 days are deleted automatically.

## 1. Put the website online (free, about 2 minutes)
Android only lets websites read location over **https**, so the site must be hosted.

**Easiest: Netlify Drop**
1. On a computer, open https://app.netlify.com/drop and sign in (free).
2. Drag the `web` folder onto the page.
3. You get a link like `https://something.netlify.app`. That is your app.

**Or GitHub Pages (also builds the APK):**
1. On github.com click **+ → New repository**, name it e.g. `family-locator`, choose **Public**, create it.
2. Click **uploading an existing file** and drag in everything inside this folder
   (`web`, `android`, `.github`, `README.md`). Tip: `.github` is hidden on some computers;
   if you can't see it, turn on "show hidden files". Commit to `main`.
3. Repo **Settings → Pages → Source: GitHub Actions**.
4. **Actions** tab → *Publish website* → **Run workflow**. After about a minute your site is at
   `https://YOUR-USERNAME.github.io/family-locator/`.

## 2. Parent: open the map
Open your link → **I want to see my family on the map** → **Create my family**.
Write down the family code (XXXX-XXXX-XXXX) and keep it private: anyone with it can see the map.

## 3. Your son's phone (Android)
**Option A: web app (no APK needed)**
1. On the map tap **+ Add phone** → **Share link** and send it to his phone.
2. On his phone open the link in **Chrome**, enter his name, tap **I agree. Start sharing**, allow location.
3. Chrome menu ⋮ → **Install app** (or *Add to Home screen*). It now opens like a normal app.
4. Limitation: a web page only sends location while it is open on screen.

**Option B: Android app (keeps working with the screen off)**
1. Put this whole folder in a GitHub repository. The included workflow
   (`.github/workflows/build-apk.yml`) builds the APK automatically:
   repo → **Actions** → *Build APK* → download `FamilyLocator-apk`.
   (Or open the `android` folder in Android Studio → Build → Build APK.)
2. Copy the APK to his phone, open it, allow "Install unknown apps" for that one time.
3. Open **Family Locator**, enter the family code and his name, allow location
   ("Allow all the time" keeps it working after a restart) and notifications, and tap
   "Don't let battery saver stop sharing".
4. A permanent notification "Your location is being shared" shows while it runs.

## Using the map
* Each phone appears as a coloured dot with its name. The list shows when it was last seen, accuracy and battery.
* **Locate now** asks the phone for an exact GPS position. The Android app answers within about 1–2 minutes; the web app within about 10 s, but only while it is open.
* Phones send a Wi-Fi / mobile-tower location (about 20–100 m) only **every 6 hours**, plus one exact GPS location whenever you tap **Locate now**. Nothing else is sent.
* **Path** draws the last 24 hours. **✕** removes a phone and deletes its history.
